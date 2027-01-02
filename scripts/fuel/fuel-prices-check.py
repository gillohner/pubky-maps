#!/usr/bin/env python3
"""Self-checks for scripts/fuel/build-fuel-prices.py without network access."""
from __future__ import annotations

from datetime import datetime, timezone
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

    def _run_prune_with_fake_gh(
        self,
        root: Path,
        view_exit: int,
        failing_delete: str,
        failing_age_hours: int = 3,
        extra_assets: tuple[object, ...] = (),
        assets_override: object = None,
        payload_override: object = ...,
    ) -> tuple[subprocess.CompletedProcess, list[str]]:
        """Runs prune-fuel-assets.py against a fake `gh` that lists `it-old*`/`fr-old*`/`hr-old*` and fails as told."""
        now = datetime.now(timezone.utc).timestamp()

        def ago(hours: int) -> str:
            return datetime.fromtimestamp(now - hours * 3600, timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

        manifest = root / "fuel-manifest.json"
        manifest.write_text(json.dumps({"version": 1, "countries": [{"country": "it", "file": "it-curr0000.json.gz"}]}), encoding="utf-8")
        assets = {
            "assets": [
                {"name": "fuel-manifest.json", "updatedAt": "2020-01-01T00:00:00Z"},
                {"name": "it-curr0000.json.gz", "updatedAt": "2020-01-01T00:00:00Z"},
                {"name": "fr-old00000.json.gz", "updatedAt": ago(3)},
                {"name": "hr-old00000.json.gz", "updatedAt": ago(failing_age_hours)},
                {"name": "it-old00000.json.gz", "updatedAt": ago(3)},
                *extra_assets,
            ]
        }
        if assets_override is not None:
            assets = {"assets": assets_override}
        if payload_override is not ...:
            assets = payload_override
        (root / "assets.json").write_text(json.dumps(assets), encoding="utf-8")
        deleted = root / "deleted.txt"
        bin_dir = root / "bin"
        bin_dir.mkdir()
        fake_gh = bin_dir / "gh"
        fake_gh.write_text(
            textwrap.dedent(
                f"""\
                #!/bin/sh
                if [ "$2" = view ]; then
                  [ {view_exit} -eq 0 ] || {{ echo "HTTP 500: Server Error" >&2; exit {view_exit}; }}
                  cat "{root / 'assets.json'}"
                  exit 0
                fi
                if [ "$4" = "{failing_delete}" ]; then echo "HTTP 500: Server Error" >&2; exit 1; fi
                echo "$4" >> "{deleted}"
                """
            ),
            encoding="utf-8",
        )
        fake_gh.chmod(0o755)
        env = dict(os.environ, PATH=f"{bin_dir}{os.pathsep}{os.environ.get('PATH', '')}")
        result = subprocess.run(
            [sys.executable, "-I", str(HERE / "prune-fuel-assets.py"), "--manifest", str(manifest), "--repo", "owner/repo"],
            env=env,
            capture_output=True,
            text=True,
        )
        names = deleted.read_text(encoding="utf-8").split() if deleted.exists() else []
        return result, names

    def test_prune_warns_on_a_failed_delete_and_deletes_the_rest(self):
        with tempfile.TemporaryDirectory() as tmp:
            result, deleted = self._run_prune_with_fake_gh(Path(tmp), view_exit=0, failing_delete="hr-old00000.json.gz")
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual(["fr-old00000.json.gz", "it-old00000.json.gz"], deleted)
            self.assertIn("::warning::could not delete hr-old00000.json.gz", result.stdout)
            self.assertNotIn("Traceback", result.stderr)

    def test_prune_fails_when_a_file_due_for_a_day_still_cannot_be_deleted(self):
        with tempfile.TemporaryDirectory() as tmp:
            # 1 h before it may be deleted, then a day of runs that could not delete it.
            result, deleted = self._run_prune_with_fake_gh(Path(tmp), view_exit=0, failing_delete="hr-old00000.json.gz", failing_age_hours=26)
            self.assertEqual(1, result.returncode, result.stdout)
            self.assertEqual(["fr-old00000.json.gz", "it-old00000.json.gz"], deleted)
            self.assertIn("::error::could not delete files due for a day: hr-old00000.json.gz", result.stdout)

    def test_prune_warns_when_the_release_cannot_be_listed(self):
        with tempfile.TemporaryDirectory() as tmp:
            result, deleted = self._run_prune_with_fake_gh(Path(tmp), view_exit=1, failing_delete="")
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual([], deleted)
            self.assertIn("::warning::could not list the fuel-prices release's files", result.stdout)
            self.assertNotIn("Traceback", result.stderr)

    def test_prune_skips_listed_entries_that_are_not_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            result, deleted = self._run_prune_with_fake_gh(
                Path(tmp), view_exit=0, failing_delete="", extra_assets=("oops", None, ["x"], 7)
            )
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual(["fr-old00000.json.gz", "hr-old00000.json.gz", "it-old00000.json.gz"], deleted)
            self.assertIn("::warning::skipped 4 listed fuel-prices release entries that are not objects", result.stdout)
            self.assertNotIn("Traceback", result.stderr)

    def test_prune_warns_when_the_listed_files_are_not_a_list(self):
        with tempfile.TemporaryDirectory() as tmp:
            result, deleted = self._run_prune_with_fake_gh(
                Path(tmp), view_exit=0, failing_delete="", assets_override={"name": "fr-old00000.json.gz"}
            )
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual([], deleted)
            self.assertIn("::warning::could not list the fuel-prices release's files", result.stdout)
            self.assertNotIn("Traceback", result.stderr)

    def test_prune_warns_when_the_listed_files_are_empty_but_not_a_list_or_missing(self):
        # `gh` lists the release's files as a JSON list (fuel-manifest.json was just uploaded). An answer whose
        # `assets` is missing, null or another falsy non-list has changed shape; it is not an empty release.
        for payload in ({"assets": {}}, {"assets": 0}, {"assets": False}, {"assets": ""}, {"assets": None}, {}, None, []):
            with self.subTest(payload=payload), tempfile.TemporaryDirectory() as tmp:
                result, deleted = self._run_prune_with_fake_gh(
                    Path(tmp), view_exit=0, failing_delete="", payload_override=payload
                )
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual([], deleted)
                self.assertIn("::warning::could not list the fuel-prices release's files", result.stdout)
                self.assertNotIn("Traceback", result.stderr)

    def test_prune_reads_an_empty_listed_files_list_without_a_warning(self):
        with tempfile.TemporaryDirectory() as tmp:
            result, deleted = self._run_prune_with_fake_gh(Path(tmp), view_exit=0, failing_delete="", assets_override=[])
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual([], deleted)
            self.assertNotIn("::warning::", result.stdout)
            self.assertNotIn("Traceback", result.stderr)

    def test_dk_merges_ok_shell_and_q8_with_dkk_currency_and_prev_coords(self):
        ok_payload = {
            "items": [
                {
                    "facility_number": 1034,
                    "street": "Bramhalevej",
                    "house_number": "2",
                    "postal_code": 6100,
                    "city": "Haderslev",
                    "coordinates": {"latitude": 55.295925, "longitude": 9.424641},
                    "last_updated_time": "2026-12-29T14:31:44.0398996+01:00",
                    "prices": [
                        {"product_name": "Blyfri 95", "price": 13.49},
                        {"product_name": "Svovlfri Diesel", "price": 14.49},
                        {"product_name": "Oktan 100", "price": 15.99},
                        {"product_name": "Bogus", "price": 120.0},
                    ],
                },
            ]
        }
        shell_rows = [
            {
                "stationId": "D820",
                "brand": "Shell",
                "street": "ØSTERGADE 1",
                "houseNumber": None,
                "postalCode": "4171",
                "city": "GLUMSØ",
                "coordinates": {"latitude": "55.353391", "longitude": "11.691900"},
                "prices": [
                    {
                        "fuelType": "Autodiesel",
                        "octane": None,
                        "productName": "FuelSave Diesel",
                        "price": "14.59",
                        "currency": "DKK",
                        "lastUpdated": "2026-12-28T10:50:00.000",
                    },
                    {
                        "fuelType": "Autodiesel",
                        "octane": None,
                        "productName": "V-Power Diesel",
                        "price": "15.59",
                        "currency": "DKK",
                        "lastUpdated": "2026-12-28T10:50:00.000",
                    },
                    {
                        "fuelType": "Autobenzin",
                        "octane": "98",
                        "productName": "V-Power",
                        "price": "16.09",
                        "currency": "DKK",
                        "lastUpdated": "2026-12-28T10:50:00.000",
                    },
                ],
            }
        ]
        q8_prices = {
            "data": {
                "stationsPrices": [
                    {
                        "stationId": "8001",
                        "stationName": "F24",
                        "address": "Dronningemaen 34 Svendborg 5700 Danmark",
                        "products": [
                            {"productId": "1", "productName": "GoEasy 95 Extra E5", "price": 14.89, "unit": "L", "priceChangeDate": "2026-12-22T00:01:00Z"},
                            {"productId": "2", "productName": "GoEasy 95 E10", "price": 13.49, "unit": "L", "priceChangeDate": "2026-12-22T00:01:00Z"},
                            {"productId": "5", "productName": "Neste MY (HVO100)", "price": 24.99, "unit": "L", "priceChangeDate": "2026-12-29T00:01:00Z"},
                            {"productId": "6", "productName": "GoEasy Diesel", "price": 14.49, "unit": "L", "priceChangeDate": "2026-12-29T00:01:00Z"},
                            {"productId": "8", "productName": "GoEasy Diesel Extra", "price": 15.79, "unit": "L", "priceChangeDate": "2026-12-29T00:01:00Z"},
                            {"productId": "14", "productName": "AdBlue", "price": 10.14, "unit": "L", "priceChangeDate": "2026-12-01T09:18:00Z"},
                            {"productId": "9", "productName": "HPC", "price": 3.5, "unit": "kWh", "priceChangeDate": "2026-12-29T00:01:00Z"},
                        ],
                    },
                    {
                        "stationId": "8003",
                        "stationName": "Q8 Service",
                        "address": "Hummeltoftevej 45 Virum 2830 Danmark",
                        "products": [
                            {"productId": "6", "productName": "GoEasy Diesel", "price": 14.69, "unit": "L", "priceChangeDate": "2026-12-29T00:01:00Z"},
                        ],
                    },
                ]
            }
        }
        q8_details = [
            {
                "street": "Hummeltoftevej 45",
                "postalCode": "2830",
                "city": "Virum",
                "latitude": 55.79504,
                "longitude": 12.46311,
                "network": "Q8",
            }
        ]
        prev_q8_coords = {
            "q8:8001": (55.0598, 10.6134, "Dronningemaen 34 Svendborg 5700"),
        }
        out = MOD.parse_dk_payloads(
            ok_payload=ok_payload,
            shell_rows=shell_rows,
            q8_prices_payload=q8_prices,
            q8_details=q8_details,
            prev_q8_coords=prev_q8_coords,
            fetched_at=1_798_555_000,
        )
        self.assertEqual("dk", out["country"])
        self.assertEqual("DKK", out["currency"])
        self.assertEqual(4, len(out["stations"]))
        by_id = {s["id"]: s for s in out["stations"]}
        self.assertEqual("OK", by_id["ok:1034"]["brand"])
        self.assertEqual(
            {"petrol95": 13.49, "diesel": 14.49, "petrol100": 15.99},
            {p["grade"]: p["price"] for p in by_id["ok:1034"]["prices"]},
        )
        self.assertEqual("Shell", by_id["shell:D820"]["brand"])
        self.assertEqual(
            {"diesel": 14.59, "diesel_plus": 15.59, "petrol98": 16.09},
            {p["grade"]: p["price"] for p in by_id["shell:D820"]["prices"]},
        )
        self.assertEqual("F24", by_id["q8:8001"]["brand"])
        self.assertAlmostEqual(55.0598, by_id["q8:8001"]["lat"], places=4)
        self.assertEqual(
            {"petrol95": 14.89, "e10": 13.49, "hvo": 24.99, "diesel": 14.49, "diesel_plus": 15.79, "adblue": 10.14},
            {p["grade"]: p["price"] for p in by_id["q8:8001"]["prices"]},
        )
        self.assertEqual("Q8", by_id["q8:8003"]["brand"])
        self.assertAlmostEqual(55.79504, by_id["q8:8003"]["lat"], places=5)
        self.assertEqual("EUR", MOD.SOURCES["fr"]["currency"])
        self.assertEqual("DKK", MOD.SOURCES["dk"]["currency"])
        with tempfile.TemporaryDirectory() as tmp:
            entry = MOD.write_country_gz(Path(tmp), "dk", out)
            self.assertEqual("DKK", entry["currency"])

    def test_dk_fuel_edge_cases_address_boundaries_and_warm_cache(self):
        self.assertEqual(("hvo", "L"), MOD.normalize_dk_ok_fuel("HVO100"))
        self.assertEqual(("e10", "L"), MOD.normalize_dk_ok_fuel("Blyfri 95 E10"))
        self.assertEqual(("adblue", "L"), MOD.normalize_dk_ok_fuel("AdBlue"))

        # Boundary-aware address matching: "Vej 1" must not match "Vej 12" (would miss -> omitted, never wrong station).
        q8_prices = {
            "data": {
                "stationsPrices": [
                    {
                        "stationId": "9001",
                        "stationName": "F24",
                        "address": "Vej 12 Odense 5000 Danmark",
                        "products": [{"productId": "6", "productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}],
                    }
                ]
            }
        }
        out = MOD.parse_dk_payloads(
            ok_payload={"items": []},
            shell_rows=[],
            q8_prices_payload=q8_prices,
            q8_details=[{"street": "Vej 1", "postalCode": "5000", "latitude": 55.4, "longitude": 10.4}],
            fetched_at=1_798_555_000,
        )
        self.assertEqual([], out["stations"])

        # Warm fetch_dk reuses prev_q8_coords without calling GetAllStations / GetStationDetails,
        # even when an EV-only (kWh) Q8 station is absent from the saved fuel bundle.
        with tempfile.TemporaryDirectory() as tmp:
            prev = Path(tmp)
            prev_payload = {
                "country": "dk",
                "currency": "DKK",
                "fetchedAt": 1000,
                "sourceUpdatedAt": 1000,
                "stations": [
                    {"id": "q8:8001", "lat": 55.0598, "lon": 10.6134, "brand": "F24", "address": "Dronningemaen 34 Svendborg 5700", "prices": [{"grade": "diesel", "price": 14.49}]},
                ],
            }
            prev_entry = MOD.write_country_gz(prev, "dk", prev_payload)
            asked_urls: list[str] = []
            orig_get = MOD.http_get
            orig_post = MOD.http_post_json

            def fake_get(url, timeout=40, retries=3):
                asked_urls.append(url)
                if "ok.dk" in url:
                    return {}, b'{"items": []}'
                if "geoapp.me" in url:
                    return {}, b"[]"
                if "q8.dk" in url:
                    return {}, json.dumps(
                        {
                            "data": {
                                "stationsPrices": [
                                    {
                                        "stationId": "8001",
                                        "stationName": "F24",
                                        "address": "Dronningemaen 34 Svendborg 5700 Danmark",
                                        "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}],
                                    },
                                    {
                                        "stationId": "8099",
                                        "stationName": "Q8 Service",
                                        "address": "Ladestation 1 Odense 5000 Danmark",
                                        "products": [{"productName": "HPC", "price": 3.5, "unit": "kWh"}],
                                    },
                                ]
                            }
                        }
                    ).encode("utf-8")
                raise AssertionError(f"Unexpected GET {url}")

            def fail_post(url, body, timeout=25, retries=3):
                raise AssertionError(f"Unexpected POST {url}")

            MOD.http_get = fake_get
            MOD.http_post_json = fail_post
            try:
                res = MOD.fetch_dk(2000, previous_dir=prev, prev_entry=prev_entry)
            finally:
                MOD.http_get = orig_get
                MOD.http_post_json = orig_post
            self.assertEqual(1, len(res["stations"]))
            self.assertEqual("q8:8001", res["stations"][0]["id"])
            self.assertEqual(3, len(asked_urls))

    def test_dk_shell_down_keeps_old_shell_stations_and_fails_only_when_all_three_fail(self):
        def make_ok(price: float) -> bytes:
            return json.dumps({
                "items": [{
                    "facility_number": "1",
                    "street": "Hovedgaden",
                    "house_number": "1",
                    "postal_code": "4000",
                    "city": "Roskilde",
                    "coordinates": {"latitude": 55.64, "longitude": 12.08},
                    "last_updated_time": "2026-12-29T12:00:00+00:00",
                    "prices": [{"product_name": "Blyfri 95", "price": price}],
                }]
            }).encode("utf-8")

        def make_q8(price: float) -> bytes:
            return json.dumps({
                "data": {
                    "stationsPrices": [{
                        "stationId": "8001",
                        "stationName": "Q8 Service",
                        "address": "Hummeltoftevej 45 Virum 2830 Danmark",
                        "products": [{"productName": "GoEasy Diesel", "price": price, "unit": "L", "priceChangeDate": "2026-12-29T12:00:00Z"}],
                    }]
                }
            }).encode("utf-8")

        with tempfile.TemporaryDirectory() as tmp:
            prev = Path(tmp)
            prev_payload = {
                "country": "dk",
                "currency": "DKK",
                "fetchedAt": 1000,
                "sourceUpdatedAt": 1000,
                "stations": [
                    {"id": "ok:1", "lat": 55.64, "lon": 12.08, "brand": "OK", "prices": [{"grade": "petrol95", "price": 13.99, "at": 1000}]},
                    {"id": "shell:D1", "lat": 55.65, "lon": 12.09, "brand": "Shell", "prices": [{"grade": "diesel", "price": 14.19, "at": 1000}]},
                    {"id": "q8:8001", "lat": 55.79504, "lon": 12.46311, "brand": "Q8", "address": "Hummeltoftevej 45 Virum 2830", "prices": [{"grade": "diesel", "price": 14.29, "at": 1000}]},
                ],
            }
            prev_entry = MOD.write_country_gz(prev, "dk", prev_payload)

            orig_get = MOD.http_get
            shell_mode = "down"

            def fake_get(url, timeout=40, retries=3):
                if "ok.dk" in url:
                    return {}, make_ok(13.29) if shell_mode == "down" else (_ for _ in ()).throw(RuntimeError("ok down"))
                if "geoapp.me" in url:
                    if shell_mode == "down":
                        raise RuntimeError("shell down")
                    if shell_mode == "all_down":
                        raise RuntimeError("shell down")
                    return {}, b"[]"
                if "q8.dk" in url:
                    return {}, make_q8(14.09) if shell_mode == "down" else (_ for _ in ()).throw(RuntimeError("q8 down"))
                raise AssertionError(f"Unexpected GET {url}")

            MOD.http_get = fake_get
            try:
                res = MOD.fetch_dk(2000, previous_dir=prev, prev_entry=prev_entry)
                by_id = {s["id"]: s for s in res["stations"]}
                self.assertEqual({"ok:1", "shell:D1", "q8:8001"}, set(by_id.keys()))
                self.assertEqual(13.29, by_id["ok:1"]["prices"][0]["price"])
                self.assertEqual(14.09, by_id["q8:8001"]["prices"][0]["price"])
                # Shell kept its old station and old price timestamp.
                self.assertEqual(14.19, by_id["shell:D1"]["prices"][0]["price"])
                self.assertEqual(1000, by_id["shell:D1"]["prices"][0]["at"])

                shell_mode = "all_down"
                with self.assertRaises(Exception):
                    MOD.fetch_dk(3000, previous_dir=prev, prev_entry=prev_entry)
            finally:
                MOD.http_get = orig_get

    def test_all_three_dk_down_for_4_days_publishes_other_countries_and_ends_red(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            prev = root / "prev"
            out = root / "out"
            stale_file = root / "stale.txt"
            prev.mkdir()
            dk_prev = {"country": "dk", "currency": "DKK", "fetchedAt": 1_000_000, "sourceUpdatedAt": 1_000_000, "stations": [{"id": "ok:1", "lat": 55.64, "lon": 12.08, "prices": [{"grade": "diesel", "price": 14.5}]}]}
            dk_entry = MOD.write_country_gz(prev, "dk", dk_prev)
            si_prev = {"country": "si", "currency": "EUR", "fetchedAt": 1_000_000, "sourceUpdatedAt": 1_000_000, "stations": [{"id": "1", "lat": 46.05, "lon": 14.5, "prices": [{"grade": "diesel", "price": 1.65}]}]}
            si_entry = MOD.write_country_gz(prev, "si", si_prev)
            (prev / "fuel-manifest.json").write_text(json.dumps({"version": 1, "builtAt": 1_000_000, "countries": [dk_entry, si_entry]}))

            orig_dk = MOD.FETCHERS["dk"]
            orig_si = MOD.FETCHERS["si"]
            try:
                MOD.FETCHERS["dk"] = lambda _now, **_kw: (_ for _ in ()).throw(RuntimeError("all dk chains down"))
                MOD.FETCHERS["si"] = lambda now: {"country": "si", "currency": "EUR", "fetchedAt": now, "sourceUpdatedAt": now, "stations": [{"id": "1", "lat": 46.05, "lon": 14.5, "prices": [{"grade": "diesel", "price": 1.59}]}]}
                now_4d = 1_000_000 + 4 * 86400
                manifest = MOD.build(["dk", "si"], out, prev, now_epoch=now_4d, stale_file=stale_file)
            finally:
                MOD.FETCHERS["dk"] = orig_dk
                MOD.FETCHERS["si"] = orig_si

            self.assertEqual({"dk", "si"}, {c["country"] for c in manifest["countries"]})
            self.assertTrue((out / "fuel-manifest.json").is_file())
            si_out = next(c for c in manifest["countries"] if c["country"] == "si")
            self.assertEqual(now_4d, si_out["fetchedAt"])
            self.assertEqual("dk", stale_file.read_text(encoding="utf-8").strip())

            workflow_text = (HERE.parent.parent / ".github" / "workflows" / "fuel-prices.yml").read_text(encoding="utf-8")
            self.assertIn("--stale-file", workflow_text)
            fail_step = "fail if any country fallback is older than 3 days"
            self.assertLess(workflow_text.index("publish fuel-prices release"), workflow_text.index(fail_step))
            self.assertLess(workflow_text.index(fail_step), workflow_text.rindex("stale-countries.txt"))

    def test_dk_unmatched_q8_skips_details_for_24h_and_retries_only_missing_positions(self):
        with tempfile.TemporaryDirectory() as tmp:
            prev = Path(tmp)
            out_dir = prev / "out"
            out_dir.mkdir()
            orig_get = MOD.http_get
            orig_post = MOD.http_post_json
            post_calls: list[tuple[str, object]] = []

            def fake_get(url, timeout=40, retries=3):
                if "ok.dk" in url:
                    return {}, b'{"items": []}'
                if "geoapp.me" in url:
                    return {}, b"[]"
                if "q8.dk" in url:
                    return {}, json.dumps({
                        "data": {
                            "stationsPrices": [
                                {
                                    "stationId": "8001",
                                    "stationName": "Q8 Service",
                                    "address": "Hummeltoftevej 45 Virum 2830 Danmark",
                                    "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}],
                                },
                                {
                                    "stationId": "8099",
                                    "stationName": "F24",
                                    "address": "Unmatchedvej 99 Ukendt 9999 Danmark",
                                    "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}],
                                },
                            ]
                        }
                    }).encode("utf-8")
                raise AssertionError(f"Unexpected GET {url}")

            def fake_post(url, body, timeout=25, retries=3):
                post_calls.append((url, body))
                if "GetAllStations" in url:
                    return {
                        "data": {
                            "stations": [
                                ["101", 12.46311, 55.79504, "Q8", "Virum"],
                                ["102", 10.12345, 56.12345, "F24", "Aarhus"],
                            ]
                        }
                    }
                if "GetStationDetails" in url:
                    if body["Id"] == "101":
                        return {"data": {"street": "Hummeltoftevej 45", "postalCode": "2830", "latitude": 55.79504, "longitude": 12.46311, "network": "Q8"}}
                    return {"data": {"street": "Andenvej 1", "postalCode": "8000", "latitude": 56.12345, "longitude": 10.12345, "network": "F24"}}
                raise AssertionError(f"Unexpected POST {url}")

            MOD.http_get = fake_get
            MOD.http_post_json = fake_post
            try:
                # Run 1 (cold start): queries GetAllStations + details for both 101 and 102.
                res1 = MOD.fetch_dk(1_000_000)
                entry1 = MOD.write_country_gz(out_dir, "dk", res1)
                self.assertEqual(["q8:8001"], [s["id"] for s in res1["stations"]])
                self.assertEqual(3, len(post_calls))

                # Run 2 (+2 h): unmatched 8099 is in cooldown -> zero GetAllStations / GetStationDetails calls.
                post_calls.clear()
                res2 = MOD.fetch_dk(1_000_000 + 7200, previous_dir=out_dir, prev_entry=entry1)
                entry2 = MOD.write_country_gz(out_dir, "dk", res2)
                self.assertEqual([], post_calls)

                # Run 3 (+24 h): retries details ONLY for id 102 (101 already has a known position).
                post_calls.clear()
                MOD.fetch_dk(1_000_000 + 86400, previous_dir=out_dir, prev_entry=entry2)
                detail_ids = [b["Id"] for u, b in post_calls if "GetStationDetails" in u]
                self.assertEqual(["102"], detail_ids)
            finally:
                MOD.http_get = orig_get
                MOD.http_post_json = orig_post

    def test_dk_q8_address_match_and_duplicate_position_rules(self):
        q8_prices = {
            "data": {
                "stationsPrices": [
                    {
                        "stationId": "1",
                        "stationName": "F24",
                        "address": "Vej 12 A Odense 5000 Danmark",
                        "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}],
                    },
                    {
                        "stationId": "2",
                        "stationName": "Q8 Service",
                        "address": "Motorvejen nord Roskilde 4000 Danmark",
                        "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}],
                    },
                    {
                        "stationId": "3",
                        "stationName": "Q8 Service",
                        "address": "Bygade 5 Aarhus 8000 Danmark",
                        "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}],
                    },
                    {
                        "stationId": "4",
                        "stationName": "F24",
                        "address": "Bygade 5 Aarhus 8000 Danmark",
                        "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}],
                    },
                    {
                        "stationId": "5",
                        "stationName": "Q8 Service",
                        "address": "Kongevej 10 Kolding 6000 Danmark",
                        "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}],
                    },
                    {
                        "stationId": "6",
                        "stationName": "Q8 Service",
                        "address": "Kongevej 10 Kolding 6000 Danmark",
                        "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}],
                    },
                ]
            }
        }
        q8_details = [
            # "Vej 12" must NOT match "Vej 12 A Odense 5000"
            {"street": "Vej 12", "postalCode": "5000", "latitude": 55.4, "longitude": 10.4, "network": "F24"},
            # Street without a house number must match nothing
            {"street": "Motorvejen Nord", "postalCode": "4000", "latitude": 55.62, "longitude": 12.09, "network": "Q8"},
            # Same position with one Q8 and one F24 by network -> keep both
            {"street": "Bygade 5", "postalCode": "8000", "latitude": 56.15, "longitude": 10.20, "network": "Q8"},
            {"street": "Bygade 5", "postalCode": "8000", "latitude": 56.15, "longitude": 10.20, "network": "F24"},
            # Same position both Q8 -> drop both
            {"street": "Kongevej 10", "postalCode": "6000", "latitude": 55.49, "longitude": 9.47, "network": "Q8"},
        ]
        out = MOD.parse_dk_payloads({"items": []}, [], q8_prices, q8_details=q8_details, fetched_at=1_798_555_000)
        self.assertEqual({"q8:3", "q8:4"}, {s["id"] for s in out["stations"]})

    def test_dk_wrong_shapes_do_not_crash_and_20mb_limit_enforced(self):
        # Direct parser calls with wrong shapes do not crash
        for bad in ([], "error", 42, None):
            out = MOD.parse_dk_payloads(bad, bad, bad, fetched_at=1_000_000)
            self.assertEqual([], out["stations"])

        # In fetch_dk, a wrong-shape feed counts as that chain's failure and keeps previous stations
        with tempfile.TemporaryDirectory() as tmp:
            prev = Path(tmp)
            prev_entry = MOD.write_country_gz(prev, "dk", {
                "country": "dk", "currency": "DKK", "fetchedAt": 1000, "sourceUpdatedAt": 1000,
                "stations": [
                    {"id": "ok:1", "lat": 55.64, "lon": 12.08, "brand": "OK", "prices": [{"grade": "diesel", "price": 14.5, "at": 1000}]},
                    {"id": "shell:D1", "lat": 55.65, "lon": 12.09, "brand": "Shell", "prices": [{"grade": "diesel", "price": 14.6, "at": 1000}]},
                ],
            })
            orig_get = MOD.http_get

            def bad_shape_get(url, timeout=40, retries=3):
                if "ok.dk" in url:
                    return {}, b'{"items":[{"facility_number":"1","coordinates":{"latitude":55.64,"longitude":12.08},"prices":[{"product_name":"Diesel","price":14.1}]}]}'
                if "geoapp.me" in url:
                    return {}, b'"error"'
                return {}, b"[]"

            MOD.http_get = bad_shape_get
            try:
                res = MOD.fetch_dk(2000, previous_dir=prev, prev_entry=prev_entry)
            finally:
                MOD.http_get = orig_get
            by_id = {s["id"]: s for s in res["stations"]}
            self.assertEqual(14.1, by_id["ok:1"]["prices"][0]["price"])
            self.assertEqual(14.6, by_id["shell:D1"]["prices"][0]["price"])

        # 20 MB cap on unpacked gzip response in http_post_json and http_get
        big_gz = gzip.compress(b'{"a":"' + b"x" * (20 * 1024 * 1024 + 100) + b'"}', compresslevel=1)

        class FakeResp:
            headers = {"Content-Encoding": "gzip"}
            def __init__(self, data: bytes):
                self._bio = io.BytesIO(data)
            def read(self, n: int = -1):
                return self._bio.read(n)
            def __enter__(self):
                return self
            def __exit__(self, *args):
                return False

        orig_urlopen = MOD.urllib.request.urlopen
        MOD.urllib.request.urlopen = lambda req, timeout=0: FakeResp(big_gz)
        try:
            with self.assertRaises(ValueError):
                MOD.http_post_json("https://example.invalid/", {}, retries=1)
            with self.assertRaises(ValueError):
                MOD.http_get("https://example.invalid/", retries=1)
        finally:
            MOD.urllib.request.urlopen = orig_urlopen

    def test_dk_lows_bool_dkk_min_price_and_diesel_before_octane(self):
        self.assertIsNone(MOD.parse_decimal(True, "DKK"))
        self.assertIsNone(MOD.parse_decimal(False, "EUR"))
        self.assertIsNone(MOD.parse_decimal(2.99, "DKK"))
        self.assertEqual(3.0, MOD.parse_decimal(3.0, "DKK"))
        self.assertEqual(("diesel", "L"), MOD.normalize_dk_ok_fuel("Diesel B100"))
        self.assertEqual(("diesel", "L"), MOD.normalize_dk_q8_fuel("Diesel B100", "L"))
        self.assertEqual(("diesel", "L"), MOD.normalize_dk_q8_fuel("Diesel 98", "L"))
        self.assertIsNone(MOD.normalize_dk_q8_fuel("GoEasy 98", "kW"))

    def test_dk_edge_cases_abort_cap_digit_street_prev_collision_and_fr_over_20mb(self):
        # 1. Digit-containing street name without a house number ("10. juli vej") matches nothing.
        self.assertFalse(MOD._dk_street_matches_addr("10. juli vej", "10. juli vej 12 kolding 6000"))
        self.assertTrue(MOD._dk_street_matches_addr("tårnvej 300/tæbyvej", "tårnvej 300/tæbyvej rødovre 2610"))

        # 2. Mixed prev_q8_coords + q8_details collision: Q8+Q8 dropped, Q8(prev)+F24(detail) kept.
        q8_prices = {
            "data": {
                "stationsPrices": [
                    {"stationId": "1", "stationName": "Q8 Service", "address": "Bygade 5 Aarhus 8000 Danmark", "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}]},
                    {"stationId": "2", "stationName": "F24", "address": "Bygade 5 Aarhus 8000 Danmark", "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}]},
                    {"stationId": "3", "stationName": "Q8 Service", "address": "Kongevej 10 Kolding 6000 Danmark", "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}]},
                    {"stationId": "4", "stationName": "Q8 Service", "address": "Kongevej 10b Kolding 6000 Danmark", "products": [{"productName": "GoEasy Diesel", "price": 14.49, "unit": "L"}]},
                ]
            }
        }
        prev_coords = {
            "q8:1": (56.15, 10.20, "Bygade 5 Aarhus 8000", "Q8"),
            "q8:3": (55.49, 9.47, "Kongevej 10 Kolding 6000", "Q8"),
        }
        details = [
            {"street": "Bygade 5", "postalCode": "8000", "latitude": 56.15, "longitude": 10.20, "network": "F24"},
            {"street": "Kongevej 10b", "postalCode": "6000", "latitude": 55.49, "longitude": 9.47, "network": "Q8"},
        ]
        out = MOD.parse_dk_payloads({"items": []}, [], q8_prices, q8_details=details, prev_q8_coords=prev_coords, fetched_at=1_798_555_000)
        self.assertEqual({"q8:1", "q8:2"}, {s["id"] for s in out["stations"]})

        # 3. _fetch_q8_details caps at 600 and aborted sweep leaves unmatched station retriable (not in q8Misses).
        orig_post = MOD.http_post_json
        seen_ids: list[str] = []
        def cap_post(url, body, timeout=25, retries=3):
            seen_ids.append(body["Id"])
            return {"data": {"street": f"Vej {body['Id']}", "postalCode": "8000", "latitude": 56.0, "longitude": 10.0, "network": "Q8"}}
        MOD.http_post_json = cap_post
        try:
            many_rows = [[str(i), 10.0 + i * 0.001, 56.0, "Q8", "Aarhus"] for i in range(650)]
            fetched, complete = MOD._fetch_q8_details(many_rows, known_positions=[])
            self.assertEqual(600, len(fetched))
            self.assertEqual(600, len(seen_ids))
            self.assertFalse(complete)

            MOD.http_post_json = lambda *a, **kw: (_ for _ in ()).throw(RuntimeError("details down"))
            fetched_err, complete_err = MOD._fetch_q8_details([[str(i), 10.0, 56.0, "Q8", "X"] for i in range(15)], known_positions=[])
            self.assertEqual([], fetched_err)
            self.assertFalse(complete_err)
        finally:
            MOD.http_post_json = orig_post

        # 4. Single chain < 70% inside fetch_dk keeps that chain's previous stations.
        with tempfile.TemporaryDirectory() as tmp:
            prev = Path(tmp)
            prev_entry = MOD.write_country_gz(prev, "dk", {
                "country": "dk", "currency": "DKK", "fetchedAt": 1000, "sourceUpdatedAt": 1000,
                "stations": [
                    {"id": "ok:1", "lat": 55.64, "lon": 12.08, "brand": "OK", "prices": [{"grade": "diesel", "price": 14.5, "at": 1000}]},
                    {"id": "shell:D1", "lat": 55.65, "lon": 12.09, "brand": "Shell", "prices": [{"grade": "diesel", "price": 14.6, "at": 1000}]},
                    {"id": "shell:D2", "lat": 55.66, "lon": 12.10, "brand": "Shell", "prices": [{"grade": "diesel", "price": 14.7, "at": 1000}]},
                ],
            })
            orig_get = MOD.http_get
            def partial_shell_get(url, timeout=40, retries=3):
                if "ok.dk" in url:
                    return {}, b'{"items":[{"facility_number":"1","coordinates":{"latitude":55.64,"longitude":12.08},"prices":[{"product_name":"Diesel","price":14.1}]}]}'
                if "geoapp.me" in url:
                    # 1 of 2 = 50% (< 70%) -> keep Shell's 2 old stations
                    return {}, b'[{"stationId":"D1","coordinates":{"latitude":55.65,"longitude":12.09},"prices":[{"fuelType":"Autodiesel","productName":"Diesel","price":"13.9"}]}]'
                return {}, b'{"data":{"stationsPrices":[]}}'
            MOD.http_get = partial_shell_get
            try:
                res = MOD.fetch_dk(2000, previous_dir=prev, prev_entry=prev_entry)
            finally:
                MOD.http_get = orig_get
            by_id = {s["id"]: s for s in res["stations"]}
            self.assertEqual({"ok:1", "shell:D1", "shell:D2"}, set(by_id.keys()))
            self.assertEqual(14.6, by_id["shell:D1"]["prices"][0]["price"])

        # 5. fetch_fr handles >20 MB unpacked gzip payload.
        fr_payload = json.dumps([
            {"id": 1, "latitude": "4885660", "longitude": "235220", "gazole_prix": "1.89", "adresse": "X" * 5000}
            for _ in range(4400)
        ]).encode("utf-8")
        self.assertGreater(len(fr_payload), 20 * 1024 * 1024)
        fr_gz = gzip.compress(fr_payload, compresslevel=1)
        orig_get = MOD.http_get
        def fake_fr_get(url, timeout=40, retries=3, max_bytes=MOD.MAX_HTTP_BYTES, max_unpacked_bytes=MOD.MAX_HTTP_BYTES):
            if "exports/json" in url:
                self.assertGreater(max_unpacked_bytes, 20 * 1024 * 1024)
                return {}, MOD._gunzip_limited(fr_gz, max_unpacked_bytes)
            return {}, b"{}"
        MOD.http_get = fake_fr_get
        try:
            fr_out = MOD.fetch_fr(1_000_000)
            self.assertEqual(4400, len(fr_out["stations"]))
        finally:
            MOD.http_get = orig_get

    def test_dk_single_chain_stale_4_days_backfills_time_publishes_all_and_recovers(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            run1_dir = root / "run1"
            run2_dir = root / "run2"
            run3_dir = root / "run3"
            run4_dir = root / "run4"
            stale1 = root / "stale1.txt"
            stale2 = root / "stale2.txt"
            stale3 = root / "stale3.txt"
            stale4 = root / "stale4.txt"

            t0 = 1_000_000
            t1 = t0 + 86400
            t4 = t0 + 4 * 86400
            t4_recover = t4 + 7200

            shell_up = True
            shell_price = 14.19
            ok_price = 13.49
            q8_price = 14.29

            orig_get = MOD.http_get
            orig_si = MOD.FETCHERS["si"]

            def fake_get(url, timeout=40, retries=3):
                if "ok.dk" in url:
                    return {}, json.dumps({
                        "items": [{
                            "facility_number": "1",
                            "street": "Hovedgaden",
                            "house_number": "1",
                            "postal_code": "4000",
                            "city": "Roskilde",
                            "coordinates": {"latitude": 55.64, "longitude": 12.08},
                            "last_updated_time": "2026-12-29T12:00:00+00:00",
                            "prices": [{"product_name": "Blyfri 95", "price": ok_price}],
                        }]
                    }).encode("utf-8")
                if "geoapp.me" in url:
                    if not shell_up:
                        raise RuntimeError("shell down")
                    return {}, json.dumps([{
                        "stationId": "D1",
                        "coordinates": {"latitude": 55.65, "longitude": 12.09},
                        "prices": [{"fuelType": "Autodiesel", "productName": "Diesel", "price": str(shell_price)}],
                    }]).encode("utf-8")
                if "q8.dk" in url:
                    return {}, json.dumps({
                        "data": {
                            "stationsPrices": [{
                                "stationId": "8001",
                                "stationName": "Q8 Service",
                                "address": "Hummeltoftevej 45 Virum 2830 Danmark",
                                "products": [{"productName": "GoEasy Diesel", "price": q8_price, "unit": "L", "priceChangeDate": "2026-12-29T12:00:00Z"}],
                            }]
                        }
                    }).encode("utf-8")
                raise AssertionError(f"Unexpected GET {url}")

            orig_post = MOD.http_post_json

            def fake_post(url, body, timeout=25, retries=3):
                if "GetAllStations" in url:
                    return {"data": {"stations": [["101", 12.46311, 55.79504, "Q8", "Virum"]]}}
                if "GetStationDetails" in url:
                    return {"data": {"street": "Hummeltoftevej 45", "postalCode": "2830", "latitude": 55.79504, "longitude": 12.46311, "network": "Q8"}}
                raise AssertionError(f"Unexpected POST {url}")

            MOD.http_get = fake_get
            MOD.http_post_json = fake_post
            MOD.FETCHERS["si"] = lambda now: {
                "country": "si",
                "currency": "EUR",
                "fetchedAt": now,
                "sourceUpdatedAt": now,
                "stations": [{"id": "1", "lat": 46.05, "lon": 14.5, "prices": [{"grade": "diesel", "price": 1.61, "at": now}]}],
            }
            try:
                # Run 1: all 3 Danish chains succeed; Shell price has no own "at" timestamp.
                m1 = MOD.build(["dk", "si"], run1_dir, None, now_epoch=t0, stale_file=stale1)
                self.assertEqual("", stale1.read_text(encoding="utf-8").strip())
                dk1_entry = next(c for c in m1["countries"] if c["country"] == "dk")
                dk1_json = json.loads(gzip.decompress((run1_dir / dk1_entry["file"]).read_bytes()).decode("utf-8"))
                self.assertEqual({"ok": t0, "shell": t0, "q8": t0}, dk1_json.get("chainFetchedAt"))

                # Run 2 (+1d): Shell down, OK and Q8 updated. Still <= 3 days -> green, Shell price gets at=t0.
                shell_up = False
                ok_price = 13.59
                q8_price = 14.39
                m2 = MOD.build(["dk", "si"], run2_dir, run1_dir, now_epoch=t1, stale_file=stale2)
                self.assertEqual("", stale2.read_text(encoding="utf-8").strip())
                dk2_entry = next(c for c in m2["countries"] if c["country"] == "dk")
                dk2_json = json.loads(gzip.decompress((run2_dir / dk2_entry["file"]).read_bytes()).decode("utf-8"))
                self.assertEqual({"ok": t1, "shell": t0, "q8": t1}, dk2_json.get("chainFetchedAt"))
                dk2_by_id = {s["id"]: s for s in dk2_json["stations"]}
                self.assertEqual(t0, dk2_by_id["shell:D1"]["prices"][0].get("at"))

                # Run 3 (+4d): Shell still down, OK and Q8 updated -> all countries published, Shell kept with at=t0, red with dk:shell.
                ok_price = 13.69
                q8_price = 14.49
                m3 = MOD.build(["dk", "si"], run3_dir, run2_dir, now_epoch=t4, stale_file=stale3)
                self.assertEqual({"dk", "si"}, {c["country"] for c in m3["countries"]})
                self.assertTrue((run3_dir / "fuel-manifest.json").is_file())
                si3_entry = next(c for c in m3["countries"] if c["country"] == "si")
                self.assertEqual(t4, si3_entry["fetchedAt"])
                dk3_entry = next(c for c in m3["countries"] if c["country"] == "dk")
                self.assertEqual(t4, dk3_entry["fetchedAt"])
                dk3_json = json.loads(gzip.decompress((run3_dir / dk3_entry["file"]).read_bytes()).decode("utf-8"))
                self.assertEqual({"ok": t4, "shell": t0, "q8": t4}, dk3_json.get("chainFetchedAt"))
                dk3_by_id = {s["id"]: s for s in dk3_json["stations"]}
                self.assertEqual({"ok:1", "shell:D1", "q8:8001"}, set(dk3_by_id.keys()))
                self.assertEqual(14.19, dk3_by_id["shell:D1"]["prices"][0]["price"])
                self.assertEqual(t0, dk3_by_id["shell:D1"]["prices"][0].get("at"))
                self.assertEqual(13.69, dk3_by_id["ok:1"]["prices"][0]["price"])
                self.assertEqual(14.49, dk3_by_id["q8:8001"]["prices"][0]["price"])
                self.assertEqual("dk:shell", stale3.read_text(encoding="utf-8").strip())

                # Without --stale-file, build() raises with dk:shell.
                with self.assertRaises(RuntimeError) as ctx:
                    MOD.build(["dk", "si"], root / "run3_nostale", run2_dir, now_epoch=t4)
                self.assertIn("dk:shell", str(ctx.exception))

                # Run 4 (+4d + 2h): Shell recovers -> green again, fresh Shell price and chainFetchedAt.
                shell_up = True
                shell_price = 14.05
                m4 = MOD.build(["dk", "si"], run4_dir, run3_dir, now_epoch=t4_recover, stale_file=stale4)
                self.assertEqual("", stale4.read_text(encoding="utf-8").strip())
                dk4_entry = next(c for c in m4["countries"] if c["country"] == "dk")
                dk4_json = json.loads(gzip.decompress((run4_dir / dk4_entry["file"]).read_bytes()).decode("utf-8"))
                self.assertEqual({"ok": t4_recover, "shell": t4_recover, "q8": t4_recover}, dk4_json.get("chainFetchedAt"))
                dk4_by_id = {s["id"]: s for s in dk4_json["stations"]}
                self.assertEqual(14.05, dk4_by_id["shell:D1"]["prices"][0]["price"])
            finally:
                MOD.http_get = orig_get
                MOD.http_post_json = orig_post
                MOD.FETCHERS["si"] = orig_si

    def test_dk_older_file_without_chain_times_uses_file_fetched_at(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            prev = root / "prev"
            out_2d = root / "out_2d"
            out_4d = root / "out_4d"
            stale_2d = root / "stale_2d.txt"
            stale_4d = root / "stale_4d.txt"
            prev.mkdir()

            t0 = 1_000_000
            legacy_dk = {
                "country": "dk",
                "currency": "DKK",
                "fetchedAt": t0,
                "sourceUpdatedAt": t0,
                "stations": [
                    {"id": "ok:1", "lat": 55.64, "lon": 12.08, "brand": "OK", "prices": [{"grade": "petrol95", "price": 13.49}]},
                    {"id": "shell:D1", "lat": 55.65, "lon": 12.09, "brand": "Shell", "prices": [{"grade": "diesel", "price": 14.19}]},
                ],
            }
            dk_entry = MOD.write_country_gz(prev, "dk", legacy_dk)
            (prev / "fuel-manifest.json").write_text(json.dumps({"version": 1, "builtAt": t0, "countries": [dk_entry]}))

            orig_get = MOD.http_get

            def fake_get(url, timeout=40, retries=3):
                if "ok.dk" in url:
                    return {}, json.dumps({
                        "items": [{
                            "facility_number": "1",
                            "street": "Hovedgaden",
                            "house_number": "1",
                            "postal_code": "4000",
                            "city": "Roskilde",
                            "coordinates": {"latitude": 55.64, "longitude": 12.08},
                            "prices": [{"product_name": "Blyfri 95", "price": 13.59}],
                        }]
                    }).encode("utf-8")
                if "geoapp.me" in url:
                    raise RuntimeError("shell down")
                if "q8.dk" in url:
                    return {}, b'{"data":{"stationsPrices":[]}}'
                raise AssertionError(f"Unexpected GET {url}")

            MOD.http_get = fake_get
            try:
                t2 = t0 + 2 * 86400
                m2 = MOD.build(["dk"], out_2d, prev, now_epoch=t2, stale_file=stale_2d)
                self.assertEqual("", stale_2d.read_text(encoding="utf-8").strip())
                dk2_json = json.loads(gzip.decompress((out_2d / m2["countries"][0]["file"]).read_bytes()).decode("utf-8"))
                self.assertEqual({"ok": t2, "shell": t0}, dk2_json.get("chainFetchedAt"))
                shell2 = next(s for s in dk2_json["stations"] if s["id"] == "shell:D1")
                self.assertEqual(t0, shell2["prices"][0].get("at"))

                t4 = t0 + 4 * 86400
                m4 = MOD.build(["dk"], out_4d, prev, now_epoch=t4, stale_file=stale_4d)
                self.assertEqual("dk:shell", stale_4d.read_text(encoding="utf-8").strip())
                dk4_json = json.loads(gzip.decompress((out_4d / m4["countries"][0]["file"]).read_bytes()).decode("utf-8"))
                self.assertEqual({"ok": t4, "shell": t0}, dk4_json.get("chainFetchedAt"))
                shell4 = next(s for s in dk4_json["stations"] if s["id"] == "shell:D1")
                self.assertEqual(t0, shell4["prices"][0].get("at"))
            finally:
                MOD.http_get = orig_get

    def test_dk_danish_house_letter_and_fr_uncompressed_over_20mb(self):
        # "Vej 12" must NOT match "Vej 12 Ø Odense 5000", while "Vej 12 Århus 8000" matches.
        self.assertFalse(MOD._dk_street_matches_addr("vej 12", "vej 12 ø odense 5000"))
        self.assertTrue(MOD._dk_street_matches_addr("vej 12", "vej 12 århus 8000"))
        self.assertTrue(MOD._dk_street_matches_addr("vej 12 ø", "vej 12 ø odense 5000"))

        # Uncompressed >20 MB France payload succeeds through real _http_request / _read_limited.
        fr_payload = json.dumps([
            {"id": 1, "latitude": "4885660", "longitude": "235220", "gazole_prix": "1.89", "adresse": "X" * 5000}
            for _ in range(4400)
        ]).encode("utf-8")
        self.assertGreater(len(fr_payload), 20 * 1024 * 1024)

        class FakeResp:
            headers = {}

            def __init__(self, data: bytes):
                self._bio = io.BytesIO(data)

            def read(self, n: int = -1):
                return self._bio.read(n)

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

        orig_urlopen = MOD.urllib.request.urlopen

        def fake_urlopen(req, timeout=0):
            url = req.full_url if hasattr(req, "full_url") else str(req)
            if "exports/json" in url:
                return FakeResp(fr_payload)
            return FakeResp(b"{}")

        MOD.urllib.request.urlopen = fake_urlopen
        try:
            fr_out = MOD.fetch_fr(1_000_000)
            self.assertEqual(4400, len(fr_out["stations"]))
        finally:
            MOD.urllib.request.urlopen = orig_urlopen

    def test_lu_sdmx_csv_parses_latest_observations_and_ignores_invalid_rows(self):
        petrol_csv = "\n".join(
            [
                "DATAFLOW,MEASURE,UNIT_MEASURE,FREQ,MOTOR_ENERGY,TIME_PERIOD,OBS_VALUE,UNIT_MULT",
                "LU1:DSD_PRIX_ESSENCE@DF_E5301(1.0),PRIX,EUR_LI,I,SP95,2026-12-16,1.558,0",
                "LU1:DSD_PRIX_ESSENCE@DF_E5301(1.0),PRIX,EUR_LI,I,SP95,2026-12-22,1.583,0",
                "LU1:DSD_PRIX_ESSENCE@DF_E5301(1.0),PRIX,EUR_LI,I,SP98,2026-12-22,1.702,0",
                "LU1:DSD_PRIX_ESSENCE@DF_E5301(1.0),PRIX,EUR_LI,I,SP98,2026-12-29,0.001,0",
                "LU1:DSD_PRIX_ESSENCE@DF_E5301(1.0),PRIX,EUR_LI,I,UNKNOWN,2026-12-22,1.999,0",
            ]
        )
        diesel_csv = "\n".join(
            [
                "DATAFLOW,MEASURE,UNIT_MEASURE,FREQ,MOTOR_ENERGY,TIME_PERIOD,OBS_VALUE,UNIT_MULT",
                "LU1:DSD_PRIX_ESSENCE@DF_E5302(1.0),PRIX,EUR_LI,I,DIE,2026-12-19,1.745,0",
            ]
        )
        lpg_csv = "\n".join(
            [
                "DATAFLOW,MEASURE,UNIT_MEASURE,FREQ,MOTOR_ENERGY,TIME_PERIOD,OBS_VALUE,UNIT_MULT",
                "LU1:DSD_PRIX_ESSENCE@DF_E5305(1.0),PRIX,EUR_LI,I,LPG,2026-12-22,0.861,0",
            ]
        )
        out = MOD.parse_lu_payloads(petrol_csv, diesel_csv, lpg_csv, fetched_at=1_798_568_941)
        self.assertEqual("lu", out["country"])
        self.assertEqual([], out["stations"])
        by_grade = {p["grade"]: p for p in out["maxPrices"]}
        self.assertEqual(1.745, by_grade["diesel"]["price"])
        self.assertEqual(1.583, by_grade["petrol95"]["price"])
        self.assertEqual(1.702, by_grade["petrol98"]["price"])
        self.assertEqual(0.861, by_grade["lpg"]["price"])
        self.assertEqual(1_797_894_000, by_grade["petrol95"]["at"])

    def test_be_json_parses_road_pumps_and_ignores_heating_bulk_and_b10(self):
        payload = {
            "facts": [
                {"Product": "Euro Super 95 E5 (€/L)", "Day": "30DEC26", "Price incl. VAT": 1.8150000000000064},
                {"Product": "Euro Super 95 E10 (€/L)", "Day": "30DEC26", "Price incl. VAT": 1.8080000000000065},
                {"Product": "Super Plus 98 E5 (€/L)", "Day": "30DEC26", "Price incl. VAT": 1.8880000000000066},
                {"Product": "Super Plus 98 E10 (€/L)", "Day": "30DEC26", "Price incl. VAT": 1.8850000000000067},
                {"Product": "Road Diesel B7 (€/L)", "Day": "30DEC26", "Price incl. VAT": 2.0930000000000075},
                {"Product": "Road Diesel B10 (€/L)", "Day": "30DEC26", "Price incl. VAT": 2.090},
                {"Product": "Autogas LPG (at the pump) (€/L)", "Day": "30DEC26", "Price incl. VAT": 0.956},
                {"Product": "Autogas LPG (<2000L) (€/L)", "Day": "30DEC26", "Price incl. VAT": 1.020},
                {"Product": "Heating gasoil (H0/H7) (at the pump) (€/L)", "Day": "30DEC26", "Price incl. VAT": 1.322},
                {"Product": "Road Diesel B7 (€/L)", "Day": "29DEC26", "Price incl. VAT": 9.999},
                {"Product": "Road Diesel B7 (€/L)", "Day": "31DEC26", "Price incl. VAT": True},
            ]
        }
        out = MOD.parse_be_payload(payload, fetched_at=1_798_585_500)
        self.assertEqual("be", out["country"])
        self.assertEqual([], out["stations"])
        by_grade = {p["grade"]: p for p in out["maxPrices"]}
        self.assertEqual(5, len(by_grade))
        self.assertEqual(2.093, by_grade["diesel"]["price"])
        self.assertEqual(1.815, by_grade["petrol95"]["price"])
        self.assertEqual(1.808, by_grade["e10"]["price"])
        self.assertEqual(1.888, by_grade["petrol98"]["price"])
        self.assertEqual(0.956, by_grade["lpg"]["price"])
        self.assertEqual(1_798_585_200, by_grade["diesel"]["at"])

    def test_be_drops_future_days_and_1990s_two_digit_years(self):
        # 2026-12-29 19:29:01 CET (1798568941): 30DEC26 starts tomorrow (1798585200) and must not win yet.
        fetched_at = 1_798_568_941
        payload = {
            "facts": [
                {"Product": "Road Diesel B7 (€/L)", "Day": "29DEC26", "Price incl. VAT": 1.999},
                {"Product": "Road Diesel B7 (€/L)", "Day": "30DEC26", "Price incl. VAT": 2.093},
                {"Product": "Euro Super 95 E5 (€/L)", "Day": "15MAY98", "Price incl. VAT": 0.912},
                {"Product": "Euro Super 95 E10 (€/L)", "Day": "30DEC26", "Price incl. VAT": 1.808},
            ]
        }
        out = MOD.parse_be_payload(payload, fetched_at=fetched_at)
        by_grade = {p["grade"]: p for p in out["maxPrices"]}
        self.assertEqual(["diesel"], list(by_grade.keys()))
        self.assertEqual(1.999, by_grade["diesel"]["price"])

    def test_lu_skips_future_periods_non_prix_measure_and_fetches_multiple_observations(self):
        fetched_at = 1_798_568_941  # 2026-12-29 19:29:01 CET
        petrol_csv = "\n".join(
            [
                "DATAFLOW,MEASURE,UNIT_MEASURE,FREQ,MOTOR_ENERGY,TIME_PERIOD,OBS_VALUE,UNIT_MULT",
                "LU1:DSD_PRIX_ESSENCE@DF_E5301(1.0),PRIX,EUR_LI,I,SP95,2026-12-29,1.583,0",
                "LU1:DSD_PRIX_ESSENCE@DF_E5301(1.0),PRIX,EUR_LI,I,SP95,2026-12-30,1.699,0",
                "LU1:DSD_PRIX_ESSENCE@DF_E5301(1.0),HTVA,EUR_LI,I,SP98,2026-12-29,1.400,0",
                "LU1:DSD_PRIX_ESSENCE@DF_E5301(1.0),PRIX,EUR_LI,I,SP98,2026-12-22,1.702,0",
            ]
        )
        diesel_csv = "MOTOR_ENERGY,MEASURE,TIME_PERIOD,OBS_VALUE\nDIE,PRIX,2026-12-29,1.745\n"
        lpg_csv = "MOTOR_ENERGY,MEASURE,TIME_PERIOD,OBS_VALUE\nLPG,PRIX,2026-12-29,0.861\n"
        out = MOD.parse_lu_payloads(petrol_csv, diesel_csv, lpg_csv, fetched_at=fetched_at)
        by_grade = {p["grade"]: p for p in out["maxPrices"]}
        self.assertEqual(1.583, by_grade["petrol95"]["price"])
        self.assertEqual(1.702, by_grade["petrol98"]["price"])

        seen_urls = []
        orig_get = MOD.http_get

        def fake_get(url, **kwargs):
            seen_urls.append(url)
            if "DF_E5301" in url:
                return {}, petrol_csv.encode("utf-8")
            if "DF_E5302" in url:
                return {}, diesel_csv.encode("utf-8")
            if "DF_E5305" in url:
                return {}, lpg_csv.encode("utf-8")
            raise AssertionError(f"unexpected url: {url}")

        MOD.http_get = fake_get
        try:
            MOD.fetch_lu(fetched_at=fetched_at)
        finally:
            MOD.http_get = orig_get
        self.assertEqual(3, len(seen_urls))
        for url in seen_urls:
            self.assertNotIn("lastNObservations=1", url)
            self.assertIn("lastNObservations=5", url)

    def test_lu_partial_flow_fallback_and_max_price_drop_guard(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            prev = root / "prev"
            out_2d = root / "out_2d"
            out_4d = root / "out_4d"
            out_drop = root / "out_drop"
            stale_2d = root / "stale_2d.txt"
            stale_4d = root / "stale_4d.txt"
            t0 = 1_798_585_500

            petrol_ok = (
                "MOTOR_ENERGY,TIME_PERIOD,OBS_VALUE\n"
                "SP95,2026-12-22,1.583\n"
                "SP98,2026-12-22,1.702\n"
            ).encode("utf-8")
            diesel_ok = "MOTOR_ENERGY,TIME_PERIOD,OBS_VALUE\nDIE,2026-12-19,1.745\n".encode("utf-8")
            lpg_ok = "MOTOR_ENERGY,TIME_PERIOD,OBS_VALUE\nLPG,2026-12-22,0.861\n".encode("utf-8")
            lpg_fails = False
            drop_to_one = False

            orig_get = MOD.http_get

            def fake_get(url, **kwargs):
                if "DF_E5301" in url:
                    if drop_to_one:
                        return {}, b"MOTOR_ENERGY,TIME_PERIOD,OBS_VALUE\nSP95,2026-12-22,1.583\n"
                    return {}, petrol_ok
                if "DF_E5302" in url:
                    if drop_to_one:
                        raise OSError("down")
                    return {}, diesel_ok
                if "DF_E5305" in url:
                    if lpg_fails or drop_to_one:
                        raise OSError("lpg down")
                    return {}, lpg_ok
                raise AssertionError(f"unexpected url: {url}")

            MOD.http_get = fake_get
            try:
                m0 = MOD.build(["lu"], prev, None, now_epoch=t0)
                self.assertEqual(4, m0["countries"][0]["maxPriceCount"])

                lpg_fails = True
                t2 = t0 + 2 * 86400
                m2 = MOD.build(["lu"], out_2d, prev, now_epoch=t2, stale_file=stale_2d)
                self.assertEqual("", stale_2d.read_text(encoding="utf-8").strip())
                lu2 = json.loads(gzip.decompress((out_2d / m2["countries"][0]["file"]).read_bytes()).decode("utf-8"))
                self.assertEqual(4, len(lu2["maxPrices"]))
                self.assertEqual({"petrol": t2, "diesel": t2, "lpg": t0}, lu2["flowFetchedAt"])

                t4 = t0 + 4 * 86400
                MOD.build(["lu"], out_4d, prev, now_epoch=t4, stale_file=stale_4d)
                self.assertEqual("lu:lpg", stale_4d.read_text(encoding="utf-8").strip())

                # Dropping BE from 5 maxPrices to 2 (< 70%) triggers fallback to the 5-price previous file.
                be_drop = False

                def fake_be_get(url, **kwargs):
                    facts = [
                        {"Product": "Euro Super 95 E5 (€/L)", "Day": "30DEC26", "Price incl. VAT": 1.815},
                        {"Product": "Road Diesel B7 (€/L)", "Day": "30DEC26", "Price incl. VAT": 2.093},
                    ]
                    if not be_drop:
                        facts.extend([
                            {"Product": "Euro Super 95 E10 (€/L)", "Day": "30DEC26", "Price incl. VAT": 1.808},
                            {"Product": "Super Plus 98 E5 (€/L)", "Day": "30DEC26", "Price incl. VAT": 1.888},
                            {"Product": "Autogas LPG (at the pump) (€/L)", "Day": "30DEC26", "Price incl. VAT": 0.956},
                        ])
                    return {}, json.dumps({"facts": facts}).encode("utf-8")

                MOD.http_get = fake_be_get
                m_be0 = MOD.build(["be"], prev, None, now_epoch=t0)
                self.assertEqual(5, m_be0["countries"][0]["maxPriceCount"])
                be_drop = True
                m_drop = MOD.build(["be"], out_drop, prev, now_epoch=t0 + 3600)
                self.assertEqual(5, m_drop["countries"][0]["maxPriceCount"])
            finally:
                MOD.http_get = orig_get

    def test_is_parses_gasvaktin_isk_prices_and_skips_discounts_and_invalid_rows(self):
        fetched_at = 1_798_600_000
        atom_updated = 1_798_538_414
        payload = {
            "stations": [
                {
                    "key": "ao_000",
                    "name": "Baldursnes Akureyri",
                    "company": "Atlantsolía",
                    "geo": {"lat": 65.69913, "lon": -18.135231},
                    "bensin95": 232.1,
                    "bensin95_discount": 229.1,
                    "diesel": 300.9,
                    "diesel_discount": 297.9,
                },
                {
                    "key": "co_001",
                    "name": "Kauptún",
                    "company": "Costco Iceland",
                    "geo": {"lat": 64.07545, "lon": -21.91518},
                    "bensin95": 215.0,
                    "bensin95_discount": None,
                    "diesel": 1001.0,
                    "diesel_discount": None,
                },
                {
                    "key": "bad_bounds",
                    "name": "Oslo",
                    "company": "N1",
                    "geo": {"lat": 59.91, "lon": 10.75},
                    "bensin95": 230.0,
                    "diesel": 290.0,
                },
                {
                    "key": "bad_price",
                    "name": "Zero",
                    "company": "ÓB",
                    "geo": {"lat": 64.12, "lon": -21.90},
                    "bensin95": 1.99,
                    "diesel": True,
                },
            ]
        }
        out = MOD.parse_is_payload(payload, fetched_at=fetched_at, source_updated_at=atom_updated)
        self.assertEqual("is", out["country"])
        self.assertEqual("ISK", out["currency"])
        self.assertEqual(atom_updated, out["sourceUpdatedAt"])
        stations = out["stations"]
        self.assertEqual(2, len(stations))
        by_id = {s["id"]: s for s in stations}
        self.assertEqual("Atlantsolía", by_id["ao_000"]["brand"])
        self.assertEqual("Baldursnes Akureyri", by_id["ao_000"]["name"])
        self.assertEqual(
            [
                {"grade": "petrol95", "price": 232.1, "at": atom_updated},
                {"grade": "diesel", "price": 300.9, "at": atom_updated},
            ],
            by_id["ao_000"]["prices"],
        )
        self.assertEqual(
            [{"grade": "petrol95", "price": 215.0, "at": atom_updated}],
            by_id["co_001"]["prices"],
        )

    def test_is_atom_timestamp_and_fetch_fallback_and_build_round_trip(self):
        fetched_at = 1_798_600_000
        atom_xml = (
            b'<?xml version="1.0" encoding="UTF-8"?>'
            b"<feed><updated>2026-12-29T10:00:14Z</updated></feed>"
        )
        self.assertEqual(1_798_538_414, MOD._parse_atom_updated(atom_xml, fetched_at=fetched_at))
        # Small positive clock skew (e.g. 2 min) is clamped to fetched_at rather than dropped.
        skew_ts = fetched_at + 120
        skew_iso = datetime.fromtimestamp(skew_ts, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        skew_atom = f"<feed><updated>{skew_iso}</updated></feed>".encode("utf-8")
        self.assertEqual(fetched_at, MOD._parse_atom_updated(skew_atom, fetched_at=fetched_at))
        # Large clock skew (1 hour) and far-future dates are rejected.
        large_skew_iso = datetime.fromtimestamp(fetched_at + 3600, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        self.assertIsNone(MOD._parse_atom_updated(f"<feed><updated>{large_skew_iso}</updated></feed>".encode("utf-8"), fetched_at=fetched_at))
        future_atom = b"<feed><updated>2030-01-01T00:00:00Z</updated></feed>"
        self.assertIsNone(MOD._parse_atom_updated(future_atom, fetched_at=fetched_at))

        sample_json = json.dumps(
            {
                "stations": [
                    {
                        "key": "n1_001",
                        "name": "Ártúnshöfði",
                        "company": "N1",
                        "geo": {"lat": 64.1275, "lon": -21.8256},
                        "bensin95": 249.4,
                        "diesel": 312.8,
                    }
                ]
            }
        ).encode("utf-8")

        orig_get = MOD.http_get
        atom_mode = "valid"
        seen_atom_kwargs: list[dict[str, object]] = []

        def fake_get(url, **kwargs):
            if url.endswith("gas.min.json"):
                return {}, sample_json
            if url.endswith("gas.min.json.atom"):
                seen_atom_kwargs.append(kwargs)
                if atom_mode == "valid":
                    return {}, atom_xml
                if atom_mode == "skew":
                    return {}, skew_atom
                if atom_mode == "future":
                    return {}, future_atom
                raise OSError("atom unavailable")
            raise AssertionError(f"unexpected url: {url}")

        MOD.http_get = fake_get
        try:
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                good_dir = root / "good"
                manifest = MOD.build(["is"], good_dir, None, now_epoch=fetched_at)
                entry = manifest["countries"][0]
                self.assertEqual("is", entry["country"])
                self.assertEqual("ISK", entry["currency"])
                self.assertEqual(96, entry["rhythmHours"])
                self.assertEqual(168, entry["priceRhythmHours"])
                self.assertEqual(1, entry["stationCount"])
                self.assertEqual(1_798_538_414, entry["sourceUpdatedAt"])
                self.assertEqual({}, seen_atom_kwargs[-1])

                # Small clock skew succeeds and clamps sourceUpdatedAt to now_epoch.
                atom_mode = "skew"
                skew_dir = root / "skew"
                skew_manifest = MOD.build(["is"], skew_dir, None, now_epoch=fetched_at)
                self.assertEqual(fetched_at, skew_manifest["countries"][0]["sourceUpdatedAt"])

                # Far-future Atom timestamp fails fetch_is rather than stamping fetched_at.
                atom_mode = "future"
                with self.assertRaises(ValueError):
                    MOD.fetch_is(fetched_at)

                # Atom fetch error fails fetch_is (using default retries), so build keeps the
                # previous bundle with its real timestamps and triggers the 3-day stale error.
                atom_mode = "error"
                with self.assertRaises(OSError):
                    MOD.fetch_is(fetched_at)
                fallback_dir = root / "fallback"
                fb_manifest = MOD.build(["is"], fallback_dir, good_dir, now_epoch=fetched_at + 3600)
                fb_entry = fb_manifest["countries"][0]
                self.assertEqual(fetched_at, fb_entry["fetchedAt"])
                self.assertEqual(1_798_538_414, fb_entry["sourceUpdatedAt"])
                stale_dir = root / "stale"
                with self.assertRaises(RuntimeError):
                    MOD.build(["is"], stale_dir, good_dir, now_epoch=fetched_at + 4 * 86400)
        finally:
            MOD.http_get = orig_get

    @staticmethod
    def _au_rss(build: str, items: list[tuple[str, str, str, float, float]]) -> bytes:
        """One FuelWatch RSS answer: items are (trading name, date, price in cents, lat, lon)."""
        rows = "".join(
            f"<item><brand>Ampol</brand><date>{day}</date><price>{cents}</price>"
            f"<trading-name>{name}</trading-name><location>PERTH</location><address>1 Sample St</address>"
            f"<latitude>{lat}</latitude><longitude>{lon}</longitude></item>"
            for name, day, cents, lat, lon in items
        )
        return (
            f'\ufeff<?xml version="1.0" encoding="utf-8"?><rss version="2.0"><channel>'
            f"<lastBuildDate>{build}</lastBuildDate>{rows}</channel></rss>"
        ).encode("utf-8")

    @staticmethod
    def _perth(text: str) -> int:
        return int(datetime.fromisoformat(text).replace(tzinfo=MOD._PERTH_TZ).timestamp())

    def test_au_parses_fuelwatch_rss_converts_cents_and_rejects_doctype_and_bad_bounds(self):
        fetched_at = self._perth("2026-12-31T07:00:35")
        day_start = self._perth("2026-12-31T06:00:00")
        rss_p1 = b"""\xef\xbb\xbf<?xml version="1.0" encoding="utf-8"?>
<rss version="2.0"><channel>
  <lastBuildDate>Thu, 31 Dec 2026 07:00:35 +0800</lastBuildDate>
  <item>
    <brand>Reddy Express</brand>
    <date>2026-12-31</date>
    <price>167.7</price>
    <trading-name>Shell Reddy Express Example</trading-name>
    <location>CENTENNIAL PARK</location>
    <address>250 Example Hwy</address>
    <latitude>-35.009895</latitude>
    <longitude>117.870443</longitude>
  </item>
  <item>
    <brand>Ampol</brand>
    <date>2026-12-31</date>
    <price>49.9</price>
    <trading-name>Too Cheap</trading-name>
    <location>PERTH</location>
    <address>1 Sample St</address>
    <latitude>-31.9505</latitude>
    <longitude>115.8605</longitude>
  </item>
  <item>
    <brand>BP</brand>
    <date>2026-12-31</date>
    <price>189.9</price>
    <trading-name>Sydney Station</trading-name>
    <location>SYDNEY</location>
    <address>10 George St</address>
    <latitude>-33.8688</latitude>
    <longitude>151.2093</longitude>
  </item>
</channel></rss>"""
        rss_p4 = b"""<?xml version="1.0" encoding="utf-8"?>
<rss version="2.0"><channel>
  <lastBuildDate>Thu, 31 Dec 2026 07:00:39 +0800</lastBuildDate>
  <item>
    <brand>Reddy Express</brand>
    <date>2026-12-31</date>
    <price>202.7</price>
    <trading-name>Shell Reddy Express Example</trading-name>
    <location>CENTENNIAL PARK</location>
    <address>250 Example Hwy</address>
    <latitude>-35.009895</latitude>
    <longitude>117.870443</longitude>
  </item>
  <item>
    <brand>Reddy Express</brand>
    <date>2026-12-31</date>
    <price>205.5</price>
    <trading-name>Shell Reddy Express Example</trading-name>
    <location>CENTENNIAL PARK</location>
    <address>250 Example Hwy</address>
    <latitude>-35.009895</latitude>
    <longitude>117.870443</longitude>
  </item>
  <item>
    <brand>Ampol</brand>
    <date>2026-12-30</date>
    <price>150.0</price>
    <trading-name>Yesterday Only</trading-name>
    <location>PERTH</location>
    <address>2 Sample St</address>
    <latitude>-31.95</latitude>
    <longitude>115.86</longitude>
  </item>
</channel></rss>"""
        rss_p11 = b"""<?xml version="1.0" encoding="utf-8"?>
<rss version="2.0"><channel>
  <lastBuildDate>Thu, 31 Dec 2026 07:00:47 +0800</lastBuildDate>
  <item>
    <brand>EG Ampol</brand>
    <date>2026-12-31</date>
    <price>213.5</price>
    <trading-name>Ampol Foodary Sample</trading-name>
    <location>ASCOT</location>
    <address>472 Example Hwy</address>
    <latitude>-31.925213</latitude>
    <longitude>115.951987</longitude>
  </item>
</channel></rss>"""
        out = MOD.parse_au_feeds(
            [("petrol91", rss_p1), ("diesel", rss_p4), ("diesel_plus", rss_p11)],
            fetched_at=fetched_at,
        )
        self.assertEqual("au", out["country"])
        self.assertEqual("AUD", out["currency"])
        # Prices hold from 06:00 Perth: that is their stamp, and the feed's.
        self.assertEqual(day_start, out["sourceUpdatedAt"])
        stations = out["stations"]
        # Too cheap, outside WA and another day's price are left out.
        self.assertEqual(2, len(stations))
        by_name = {s["name"]: s for s in stations}
        sh = by_name["Shell Reddy Express Example"]
        self.assertEqual("Reddy Express", sh["brand"])
        self.assertEqual("250 Example Hwy, Centennial Park", sh["address"])
        self.assertEqual(
            [
                {"grade": "petrol91", "price": 1.677, "at": day_start},
                {"grade": "diesel", "price": 2.027, "at": day_start},
            ],
            sh["prices"],
        )
        amp = by_name["Ampol Foodary Sample"]
        self.assertEqual([{"grade": "diesel_plus", "price": 2.135, "at": day_start}], amp["prices"])

        # Large future lastBuildDate (> 900 s skew) is rejected rather than stamped.
        far_future = b"""<?xml version="1.0" encoding="utf-8"?>
<rss version="2.0"><channel>
  <lastBuildDate>Thu, 31 Dec 2026 08:00:00 +0800</lastBuildDate>
</channel></rss>"""
        with self.assertRaises(ValueError):
            MOD.parse_au_feeds([("petrol91", far_future), ("diesel", rss_p4)], fetched_at=fetched_at)

        with self.assertRaisesRegex(ValueError, "DOCTYPE"):
            MOD.parse_au_feeds(
                [("petrol91", b'<!DOCTYPE foo><rss><channel><lastBuildDate>Thu, 31 Dec 2026 07:00:35 +0800</lastBuildDate></channel></rss>')],
                fetched_at=fetched_at,
            )
        with self.assertRaisesRegex(ValueError, "DOCTYPE"):
            MOD.parse_au_feeds(
                [
                    (
                        "petrol91",
                        b"<!-- " + (b"x" * 5000) + b" --><!DOCTYPE foo><rss><channel></channel></rss>",
                    )
                ],
                fetched_at=fetched_at,
            )

    def test_au_refuses_non_utf8_xml_before_parsing(self):
        fetched_at = self._perth("2026-12-31T07:00:35")
        doctype = (
            '<?xml version="1.0" encoding="utf-16"?><!DOCTYPE rss [<!ENTITY a "aaaa">]>'
            "<rss><channel><lastBuildDate>Thu, 31 Dec 2026 07:00:35 +0800</lastBuildDate></channel></rss>"
        )
        latin1 = self._au_rss("Thu, 31 Dec 2026 07:00:35 +0800", [("Caf\u00e9", "2026-12-31", "170.0", -31.95, 115.86)])
        for raw in (
            doctype.encode("utf-16"),  # with a BOM
            doctype.encode("utf-16-le"),  # without one: valid UTF-8 bytes with NULs
            doctype.encode("utf-16-be"),
            latin1.decode("utf-8").encode("latin-1", errors="ignore"),
        ):
            with self.assertRaisesRegex(ValueError, "not UTF-8|NUL"):
                MOD._au_channel(raw)
        # The same answer in UTF-8 is refused for its DTD, and a clean one parses (the real feed has a BOM).
        with self.assertRaisesRegex(ValueError, "DOCTYPE"):
            MOD._au_channel(doctype.encode("utf-8"))
        self.assertIsNotNone(MOD._au_channel(latin1).find("item"))

    def test_au_keeps_previous_file_without_or_with_too_few_core_grade_prices(self):
        fetched_at = self._perth("2026-12-31T07:00:35")
        build = "Thu, 31 Dec 2026 07:00:35 +0800"
        ten = [(f"Station {i}", "2026-12-31", "170.0", -31.9 - i * 0.01, 115.8) for i in range(10)]
        empty = self._au_rss(build, [])
        full = self._au_rss(build, ten)
        out = MOD.parse_au_feeds([("petrol91", full), ("diesel", full)], fetched_at, {"petrol91": 10, "diesel": 10})
        self.assertEqual(10, len(out["stations"]))
        # Seven of ten is still enough.
        out = MOD.parse_au_feeds([("petrol91", self._au_rss(build, ten[:7])), ("diesel", full)], fetched_at, {"petrol91": 10})
        self.assertEqual(10, len(out["stations"]))
        for feeds, prev in (
            ([("petrol91", empty), ("diesel", full)], None),
            ([("petrol91", full), ("diesel", empty)], None),
            ([("petrol91", full)], None),
            ([("petrol91", full), ("diesel", self._au_rss(build, ten[:6]))], {"diesel": 10}),
        ):
            with self.assertRaises(ValueError):
                MOD.parse_au_feeds(feeds, fetched_at, prev)

        orig_get = MOD.http_get
        diesel_items = ten

        def fake_get(url, **kwargs):
            if "Product=4&" in url:
                return {}, self._au_rss(build, diesel_items)
            return {}, full

        MOD.http_get = fake_get
        try:
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                good_dir = root / "good"
                MOD.build(["au"], good_dir, None, now_epoch=fetched_at)
                # The total stays at ten stations, yet Diesel fell to half: the previous file stays.
                diesel_items = ten[:5]
                half_dir = root / "half"
                manifest = MOD.build(["au"], half_dir, good_dir, now_epoch=fetched_at + 3600)
                self.assertEqual(fetched_at, manifest["countries"][0]["fetchedAt"])
                diesel_items = []
                none_dir = root / "none"
                manifest = MOD.build(["au"], none_dir, good_dir, now_epoch=fetched_at + 3600)
                self.assertEqual(fetched_at, manifest["countries"][0]["fetchedAt"])
        finally:
            MOD.http_get = orig_get

    def test_au_publishes_only_the_day_that_holds_at_the_fetch(self):
        # Day=today follows the Perth calendar; Day=yesterday is the day before. Day D holds from
        # D 06:00 to D+1 06:00 Perth.
        orig_get = MOD.http_get
        seen: list[str] = []
        feed_days = {"today": "2026-12-31", "yesterday": "2026-12-30"}
        build = ""

        def fake_get(url, **kwargs):
            seen.append(url)
            day = feed_days[url.rsplit("Day=", 1)[1]]
            return {}, self._au_rss(
                build,
                [("Ampol Sample", day, "175.9" if day == "2026-12-31" else "180.9", -31.955, 115.86)],
            )

        MOD.http_get = fake_get
        try:
            cases = (
                # Before 06:00 today's feed already shows prices that hold only from 06:00.
                ("2026-12-31T01:00:00", "2026-12-30T06:00:00", 1.809, True),
                ("2026-12-31T05:59:00", "2026-12-30T06:00:00", 1.809, True),
                ("2026-12-31T06:01:00", "2026-12-31T06:00:00", 1.759, False),
            )
            for now, stamp, price, asked_yesterday in cases:
                seen.clear()
                build = datetime.fromisoformat(now).replace(tzinfo=MOD._PERTH_TZ).strftime("%a, %d %b %Y %H:%M:%S %z")
                out = MOD.fetch_au(self._perth(now))
                self.assertEqual(self._perth(stamp), out["sourceUpdatedAt"], now)
                prices = out["stations"][0]["prices"]
                self.assertEqual({self._perth(stamp)}, {p["at"] for p in prices}, now)
                self.assertEqual({price}, {p["price"] for p in prices}, now)
                self.assertEqual(asked_yesterday, any("Day=yesterday" in u for u in seen), now)
                self.assertEqual(7 * (2 if asked_yesterday else 1), len(seen), now)

            # Neither feed has the day that holds now: refused, never stamped back to fit.
            feed_days = {"today": "2027-01-01", "yesterday": "2026-12-31"}
            with self.assertRaises(ValueError):
                MOD.fetch_au(self._perth("2026-12-31T05:59:00"))
        finally:
            MOD.http_get = orig_get

    def test_au_fetch_requires_all_products_and_handles_build_fallback(self):
        fetched_at = self._perth("2026-12-31T07:00:35")
        sample_xml = self._au_rss(
            "Thu, 31 Dec 2026 07:00:35 +0800",
            [("Ampol Sample", "2026-12-31", "175.9", -31.955, 115.860)],
        )
        orig_get = MOD.http_get
        fail_p11 = False
        seen_urls: list[str] = []

        def fake_get(url, **kwargs):
            seen_urls.append(url)
            if "Product=11" in url and fail_p11:
                raise OSError("p11 down")
            return {}, sample_xml

        MOD.http_get = fake_get
        try:
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                good_dir = root / "good"
                manifest = MOD.build(["au"], good_dir, None, now_epoch=fetched_at)
                entry = manifest["countries"][0]
                self.assertEqual("au", entry["country"])
                self.assertEqual("AUD", entry["currency"])
                # One FuelWatch day, then the prices are old.
                self.assertEqual(24, entry["rhythmHours"])
                self.assertEqual(24, entry["priceRhythmHours"])
                self.assertEqual(1, entry["stationCount"])
                self.assertEqual(7, len(seen_urls))

                # Any failing product feed triggers build fallback instead of publishing partial grades.
                fail_p11 = True
                with self.assertRaises(OSError):
                    MOD.fetch_au(fetched_at + 3600)
                fb_dir = root / "fb"
                fb_manifest = MOD.build(["au"], fb_dir, good_dir, now_epoch=fetched_at + 3600)
                self.assertEqual(fetched_at, fb_manifest["countries"][0]["fetchedAt"])
                stale_dir = root / "stale"
                with self.assertRaises(RuntimeError):
                    MOD.build(["au"], stale_dir, good_dir, now_epoch=fetched_at + 4 * 86400)
        finally:
            MOD.http_get = orig_get

    def _mx_places_xml(self, rows: list[tuple[str, str, float, float]]) -> bytes:
        items = "\n".join(
            f'<place place_id="{pid}"><name>{name}</name><cre_id>PL/{pid}</cre_id>'
            f"<location><x>{lon}</x><y>{lat}</y></location></place>"
            for pid, name, lat, lon in rows
        )
        return ("\ufeff<?xml version=\"1.0\" encoding=\"utf-8\"?><places>" + items + "</places>").encode("utf-8")

    def _mx_prices_xml(self, rows: list[tuple[str, list[tuple[str, str]]]]) -> bytes:
        items = []
        for pid, prices in rows:
            gp = "".join(f'<gas_price type="{kind}">{val}</gas_price>' for kind, val in prices)
            items.append(f'<place place_id="{pid}">{gp}</place>')
        return ("\ufeff<?xml version=\"1.0\" encoding=\"utf-8\"?><places>" + "".join(items) + "</places>").encode("utf-8")

    def test_mx_joins_places_prices_bounds_and_rejects_bad_coords_or_xml(self):
        fetched_at = 1_798_682_200
        places_xml = self._mx_places_xml([
            ("2039", "ESTACION HIPODROMO, S.A. DE C.V.", 32.47641, -116.9214),
            ("2040", "PETROMAX S.A. DE C.V.", 25.67123, -100.3104),
            ("13014", "ZERO COORDS S.A.", 0.0, 0.0),
            ("99999", "OUTSIDE MEXICO", 40.7128, -74.0060),
        ])
        prices_xml = self._mx_prices_xml([
            ("2039", [("regular", "23.99"), ("regular", "24.19"), ("premium", "26.49"), ("diesel", "25.89")]),
            ("2040", [("regular", "0.01"), ("regular", "9.99"), ("premium", "10.00"), ("diesel", "100.00"), ("diesel", "100.01")]),
            ("13014", [("regular", "23.50"), ("diesel", "25.50")]),
            ("99999", [("regular", "23.50"), ("diesel", "25.50")]),
            ("88888", [("regular", "23.50"), ("diesel", "25.50")]),
        ])
        out = MOD.parse_mx_feeds(places_xml, prices_xml, fetched_at=fetched_at)
        self.assertEqual("mx", out["country"])
        self.assertEqual("MXN", out["currency"])
        self.assertEqual(fetched_at, out["sourceUpdatedAt"])
        self.assertEqual(2, len(out["stations"]))
        by_id = {s["id"]: s for s in out["stations"]}
        s1 = by_id["cre-2039"]
        self.assertIsNone(s1.get("brand"))
        self.assertEqual("ESTACION HIPODROMO, S.A. DE C.V.", s1["name"])
        self.assertEqual(
            [
                {"grade": "petrol87", "price": 23.99, "at": fetched_at},
                {"grade": "petrol91", "price": 26.49, "at": fetched_at},
                {"grade": "diesel", "price": 25.89, "at": fetched_at},
            ],
            s1["prices"],
        )
        s2 = by_id["cre-2040"]
        self.assertEqual(
            [
                {"grade": "petrol91", "price": 10.0, "at": fetched_at},
                {"grade": "diesel", "price": 100.0, "at": fetched_at},
            ],
            s2["prices"],
        )

        # NaN and Inf coordinates and unknown <gas_price type=...> are dropped cleanly.
        nan_places = self._mx_places_xml([("2039", "GOOD", 19.43, -99.13)])
        nan_places = nan_places.replace(
            b"</places>",
            b'<place place_id="777"><name>NAN</name><location><x>NaN</x><y>19.4</y></location></place>'
            b'<place place_id="778"><name>INF</name><location><x>-99.1</x><y>Infinity</y></location></place></places>',
        )
        out_nan = MOD.parse_mx_feeds(
            nan_places,
            self._mx_prices_xml([
                ("2039", [("regular", "23.99"), ("premium", "26.49"), ("unknown_grade", "20.00"), ("diesel", "25.89")]),
                ("777", [("regular", "23.99")]),
                ("778", [("regular", "23.99")]),
            ]),
            fetched_at=fetched_at,
        )
        self.assertEqual(["cre-2039"], [s["id"] for s in out_nan["stations"]])
        self.assertEqual(["petrol87", "petrol91", "diesel"], [p["grade"] for p in out_nan["stations"][0]["prices"]])

        # Slight Last-Modified skew (<= 900 s) clamps to fetched_at rather than raising.
        clamped = MOD.parse_mx_feeds(places_xml, prices_xml, fetched_at=fetched_at, source_updated=fetched_at + 300)
        self.assertEqual(fetched_at, clamped["sourceUpdatedAt"])

        with self.assertRaises(ValueError):
            MOD.parse_mx_feeds(places_xml, prices_xml, fetched_at=fetched_at, source_updated=fetched_at + 1800)
        with self.assertRaisesRegex(ValueError, "DOCTYPE"):
            MOD._mx_root(b"<!DOCTYPE foo><places/>", "places")
        with self.assertRaisesRegex(ValueError, "not UTF-8|NUL"):
            MOD._mx_root("<places/>".encode("utf-16-le"), "places")

    def test_mx_keeps_previous_file_on_missing_or_shrunk_core_grades_and_fetch_error(self):
        fetched_at = 1_798_682_200
        ten_places = self._mx_places_xml([(str(100 + i), f"GAS {i}", 19.4 + i * 0.01, -99.1) for i in range(10)])
        ten_prices = self._mx_prices_xml(
            [(str(100 + i), [("regular", "23.99"), ("premium", "26.49"), ("diesel", "25.89")]) for i in range(10)]
        )
        half_diesel = self._mx_prices_xml(
            [
                (str(100 + i), [("regular", "23.99"), ("premium", "26.49")] + ([("diesel", "25.89")] if i < 5 else []))
                for i in range(10)
            ]
        )
        no_regular = self._mx_prices_xml(
            [(str(100 + i), [("premium", "26.49"), ("diesel", "25.89")]) for i in range(10)]
        )
        no_premium = self._mx_prices_xml(
            [(str(100 + i), [("regular", "23.99"), ("diesel", "25.89")]) for i in range(10)]
        )
        half_premium = self._mx_prices_xml(
            [
                (str(100 + i), [("regular", "23.99"), ("diesel", "25.89")] + ([("premium", "26.49")] if i < 5 else []))
                for i in range(10)
            ]
        )

        with self.assertRaises(ValueError):
            MOD.parse_mx_feeds(ten_places, no_regular, fetched_at)
        with self.assertRaises(ValueError):
            MOD.parse_mx_feeds(ten_places, no_premium, fetched_at)
        with self.assertRaises(ValueError):
            MOD.parse_mx_feeds(ten_places, half_diesel, fetched_at, {"petrol87": 10, "petrol91": 10, "diesel": 10})
        with self.assertRaises(ValueError):
            MOD.parse_mx_feeds(ten_places, half_premium, fetched_at, {"petrol87": 10, "petrol91": 10, "diesel": 10})

        orig_get = MOD.http_get
        current_prices = ten_prices
        fail_places = False

        def fake_get(url, **kwargs):
            if "places" in url:
                if fail_places:
                    raise OSError("places down")
                return {}, ten_places
            return {"last-modified": "Thu, 31 Dec 2026 02:00:00 GMT"}, current_prices

        MOD.http_get = fake_get
        try:
            lm_out = MOD.fetch_mx(fetched_at + 3600)
            self.assertEqual(1_798_682_400, lm_out["sourceUpdatedAt"])
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                good_dir = root / "good"
                manifest = MOD.build(["mx"], good_dir, None, now_epoch=fetched_at)
                entry = manifest["countries"][0]
                self.assertEqual("mx", entry["country"])
                self.assertEqual("MXN", entry["currency"])
                self.assertEqual(24, entry["rhythmHours"])
                self.assertEqual(168, entry["priceRhythmHours"])
                self.assertEqual(10, entry["stationCount"])

                current_prices = half_diesel
                shrunk_dir = root / "shrunk"
                fb = MOD.build(["mx"], shrunk_dir, good_dir, now_epoch=fetched_at + 3600)
                self.assertEqual(fetched_at, fb["countries"][0]["fetchedAt"])

                current_prices = ten_prices
                fail_places = True
                err_dir = root / "err"
                fb2 = MOD.build(["mx"], err_dir, good_dir, now_epoch=fetched_at + 3600)
                self.assertEqual(fetched_at, fb2["countries"][0]["fetchedAt"])

                current_prices = no_premium
                fail_places = False
                no_prem_dir = root / "no_prem"
                fb3 = MOD.build(["mx"], no_prem_dir, good_dir, now_epoch=fetched_at + 3600)
                self.assertEqual(fetched_at, fb3["countries"][0]["fetchedAt"])
        finally:
            MOD.http_get = orig_get

    def test_mx_frozen_feed_keeps_previous_times_and_moves_on_change(self):
        t0 = 1_798_682_200
        t1 = t0 + 2 * 3600
        t2 = t0 + 25 * 3600
        t3 = t0 + 27 * 3600
        t4 = t0 + 29 * 3600
        places_a = self._mx_places_xml([("100", "GAS A", 19.43, -99.13), ("101", "GAS B", 19.44, -99.14)])
        places_reordered_renamed = self._mx_places_xml(
            [("101", "GAS B RENAMED", 19.44, -99.14), ("100", "GAS A", 19.43, -99.13)]
        )
        prices_v1 = self._mx_prices_xml([
            ("100", [("regular", "23.99"), ("premium", "26.49"), ("diesel", "25.89")]),
            ("101", [("regular", "24.19"), ("premium", "26.69"), ("diesel", "25.99")]),
        ])
        prices_v1_reordered = self._mx_prices_xml([
            ("101", [("diesel", "25.99"), ("premium", "26.69"), ("regular", "24.19")]),
            ("100", [("diesel", "25.89"), ("premium", "26.49"), ("regular", "23.99")]),
        ])
        prices_v2_one_changed = self._mx_prices_xml([
            ("100", [("regular", "23.99"), ("premium", "26.49"), ("diesel", "25.89")]),
            ("101", [("regular", "24.29"), ("premium", "26.69"), ("diesel", "25.99")]),
        ])

        places_with_new = self._mx_places_xml(
            [("100", "GAS A", 19.43, -99.13), ("101", "GAS B", 19.44, -99.14), ("102", "GAS C", 19.45, -99.15)]
        )
        prices_v3_changed_and_new = self._mx_prices_xml([
            ("100", [("regular", "23.99"), ("premium", "26.49"), ("diesel", "25.79")]),
            ("101", [("regular", "24.29"), ("premium", "26.69"), ("diesel", "25.99")]),
            ("102", [("regular", "23.89"), ("premium", "26.39"), ("diesel", "25.69")]),
        ])

        orig_get = MOD.http_get
        cur_places = places_a
        cur_prices = prices_v1
        price_headers: dict[str, str] = {}

        def fake_get(url, **kwargs):
            if "places" in url:
                return {}, cur_places
            return dict(price_headers), cur_prices

        MOD.http_get = fake_get
        try:
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                d1 = root / "d1"
                d2 = root / "d2"
                d3 = root / "d3"
                d4 = root / "d4"
                d5 = root / "d5"

                def price_times(payload):
                    return {(st["id"], p["grade"]): p["at"] for st in payload["stations"] for p in st["prices"]}

                # First run without a previous file: uses fetched_at (even if Last-Modified is unreadable).
                price_headers = {"last-modified": "not-a-valid-date"}
                m1 = MOD.build(["mx"], d1, None, now_epoch=t0)
                self.assertEqual(t0, m1["countries"][0]["sourceUpdatedAt"])
                j1 = json.loads(gzip.decompress((d1 / m1["countries"][0]["file"]).read_bytes()).decode("utf-8"))
                self.assertEqual(t0, j1["sourceUpdatedAt"])
                self.assertTrue(all(p["at"] == t0 for st in j1["stations"] for p in st["prices"]))

                # Two hours later with identical prices (different XML order/name, absent Last-Modified): keeps t0.
                cur_places = places_reordered_renamed
                cur_prices = prices_v1_reordered
                price_headers = {}
                m2 = MOD.build(["mx"], d2, d1, now_epoch=t1)
                self.assertEqual(t1, m2["countries"][0]["fetchedAt"])
                self.assertEqual(t0, m2["countries"][0]["sourceUpdatedAt"])
                j2 = json.loads(gzip.decompress((d2 / m2["countries"][0]["file"]).read_bytes()).decode("utf-8"))
                self.assertEqual(t0, j2["sourceUpdatedAt"])
                self.assertTrue(all(p["at"] == t0 for st in j2["stations"] for p in st["prices"]))

                # 25 hours later with still identical prices (unreadable Last-Modified): keeps t0 so app marks Old.
                price_headers = {"last-modified": "not-a-valid-date"}
                m3 = MOD.build(["mx"], d3, d2, now_epoch=t2)
                self.assertEqual(t2, m3["countries"][0]["fetchedAt"])
                self.assertEqual(t0, m3["countries"][0]["sourceUpdatedAt"])
                j3 = json.loads(gzip.decompress((d3 / m3["countries"][0]["file"]).read_bytes()).decode("utf-8"))
                self.assertTrue(all(p["at"] == t0 for st in j3["stations"] for p in st["prices"]))

                # One changed price moves sourceUpdatedAt and that price's time to t3; the others keep t0.
                cur_prices = prices_v2_one_changed
                price_headers = {}
                m4 = MOD.build(["mx"], d4, d3, now_epoch=t3)
                self.assertEqual(t3, m4["countries"][0]["sourceUpdatedAt"])
                j4 = json.loads(gzip.decompress((d4 / m4["countries"][0]["file"]).read_bytes()).decode("utf-8"))
                self.assertEqual(t3, j4["sourceUpdatedAt"])
                times4 = price_times(j4)
                self.assertEqual(t3, times4[("cre-101", "petrol87")])
                self.assertEqual(
                    {t0},
                    {at for key, at in times4.items() if key != ("cre-101", "petrol87")},
                )

                # A valid Last-Modified dates the changed and new prices; unchanged ones keep their time.
                price_headers = {"last-modified": "Fri, 01 Jan 2027 05:00:00 GMT"}
                last_modified = 1_798_779_600
                self.assertTrue(t3 < last_modified < t4)
                cur_places = places_with_new
                cur_prices = prices_v3_changed_and_new
                m5 = MOD.build(["mx"], d5, d4, now_epoch=t4)
                self.assertEqual(last_modified, m5["countries"][0]["sourceUpdatedAt"])
                j5 = json.loads(gzip.decompress((d5 / m5["countries"][0]["file"]).read_bytes()).decode("utf-8"))
                times5 = price_times(j5)
                self.assertEqual(last_modified, times5[("cre-100", "diesel")])
                self.assertEqual(t3, times5[("cre-101", "petrol87")])
                self.assertEqual(t0, times5[("cre-100", "petrol87")])
                self.assertEqual(t0, times5[("cre-101", "diesel")])
                self.assertEqual(
                    {last_modified},
                    {at for (sid, _), at in times5.items() if sid == "cre-102"},
                )
        finally:
            MOD.http_get = orig_get

    def test_tw_parses_cpc_xml_roc_dates_and_skips_bulk_e3_and_invalid_rows(self):
        fetched_at = 1_798_934_400  # 2027-01-03 00:00:00 UTC
        xml = """<?xml version="1.0" encoding="utf-8"?>
<Dataset>
  <Table>
    <型別名稱>汽柴油零售</型別名稱>
    <產品名稱>98無鉛汽油</產品名稱>
    <銷售對象>一般自用客戶 </銷售對象>
    <交貨地點>中油自營站</交貨地點>
    <計價單位>元/ 公升</計價單位>
    <參考牌價_金額>34.7000</參考牌價_金額>
    <牌價生效日期>1151228</牌價生效日期>
  </Table>
  <Table>
    <型別名稱>汽柴油零售</型別名稱>
    <產品名稱>95無鉛汽油</產品名稱>
    <銷售對象>一般自用客戶</銷售對象>
    <交貨地點>中油自營站</交貨地點>
    <計價單位>元/ 公升</計價單位>
    <參考牌價_金額>32.7000</參考牌價_金額>
    <牌價生效日期>1151228</牌價生效日期>
  </Table>
  <Table>
    <型別名稱>汽柴油零售</型別名稱>
    <產品名稱>92無鉛汽油</產品名稱>
    <銷售對象>一般自用客戶離島免稅</銷售對象>
    <交貨地點>中油自營站</交貨地點>
    <計價單位>元/公升</計價單位>
    <參考牌價_金額>26.0000</參考牌價_金額>
    <牌價生效日期>1151228</牌價生效日期>
  </Table>
  <Table>
    <型別名稱>汽柴油零售</型別名稱>
    <產品名稱>92無鉛汽油</產品名稱>
    <銷售對象>一般自用客戶</銷售對象>
    <交貨地點>中油自營站</交貨地點>
    <計價單位>元/公升</計價單位>
    <參考牌價_金額>31.2000</參考牌價_金額>
    <牌價生效日期>1151228</牌價生效日期>
  </Table>
  <Table>
    <型別名稱>汽柴油零售</型別名稱>
    <產品名稱>92無鉛汽油</產品名稱>
    <銷售對象>一般自用客戶</銷售對象>
    <交貨地點>中油自營站</交貨地點>
    <計價單位>元/公升</計價單位>
    <參考牌價_金額>31.9000</參考牌價_金額>
    <牌價生效日期>1160104</牌價生效日期>
  </Table>
  <Table>
    <型別名稱>汽柴油零售</型別名稱>
    <產品名稱>95E3酒精汽油</產品名稱>
    <銷售對象>一般自用客戶</銷售對象>
    <交貨地點>中油自營站</交貨地點>
    <計價單位>元/ 公升</計價單位>
    <參考牌價_金額>32.7000</參考牌價_金額>
    <牌價生效日期>1151228</牌價生效日期>
  </Table>
  <Table>
    <型別名稱>汽柴油零售</型別名稱>
    <產品名稱>超級柴油</產品名稱>
    <銷售對象>一般自用客戶</銷售對象>
    <交貨地點>中油自營站</交貨地點>
    <計價單位>元/ 公升</計價單位>
    <參考牌價_金額>29.9000</參考牌價_金額>
    <牌價生效日期>1151228</牌價生效日期>
  </Table>
  <Table>
    <型別名稱>汽柴油零售</型別名稱>
    <產品名稱>超級柴油</產品名稱>
    <銷售對象>車隊卡合約客戶</銷售對象>
    <交貨地點>中油自營漁船站</交貨地點>
    <計價單位>元/ 公秉</計價單位>
    <參考牌價_金額>29900.0000</參考牌價_金額>
    <牌價生效日期>1151228</牌價生效日期>
  </Table>
  <Table>
    <型別名稱>燃料油</型別名稱>
    <產品名稱>92無鉛汽油</產品名稱>
    <銷售對象>一般自用客戶</銷售對象>
    <交貨地點>中油自營站</交貨地點>
    <計價單位>元/ 公升</計價單位>
    <參考牌價_金額>9.5000</參考牌價_金額>
    <牌價生效日期>1151228</牌價生效日期>
  </Table>
</Dataset>
""".encode("utf-8")
        out = MOD.parse_tw_xml(xml, fetched_at)
        self.assertEqual("tw", out["country"])
        self.assertEqual("TWD", out["currency"])
        self.assertEqual([], out["stations"])
        self.assertEqual(fetched_at, out["sourceUpdatedAt"])
        expected_taipei_midnight = 1_798_387_200  # 2026-12-28 00:00:00+08:00
        self.assertEqual(
            [
                {"grade": "diesel", "price": 29.9, "at": expected_taipei_midnight},
                {"grade": "petrol92", "price": 31.2, "at": expected_taipei_midnight},
                {"grade": "petrol95", "price": 32.7, "at": expected_taipei_midnight},
                {"grade": "petrol98", "price": 34.7, "at": expected_taipei_midnight},
            ],
            out["listPrices"],
        )

        # Small clock skew (within 5 minutes before Taipei midnight) clamps to fetched_at.
        slight_skew = expected_taipei_midnight - 180
        clamped = MOD.parse_tw_xml(xml, slight_skew)
        self.assertTrue(all(p["at"] == slight_skew for p in clamped["listPrices"]))

        # Pre-announced Monday price fetched Sunday evening (6 h ahead) is not in force yet and is rejected.
        sunday_evening = expected_taipei_midnight - 6 * 3600
        with self.assertRaises(ValueError):
            MOD.parse_tw_xml(xml, sunday_evening)

        # When both today's active row and a pre-announced tomorrow row exist, today's row wins.
        sunday_late_with_active = expected_taipei_midnight + 7 * 86400 - 6 * 3600  # 2027-01-03 18:00+08:00
        active_wins = MOD.parse_tw_xml(xml, sunday_late_with_active)
        self.assertEqual(
            31.2,
            next(p["price"] for p in active_wins["listPrices"] if p["grade"] == "petrol92"),
        )

        # Far-future ROC date (> 24 h ahead) is rejected.
        with self.assertRaises(ValueError):
            MOD.parse_tw_xml(xml, expected_taipei_midnight - 48 * 3600)

        # Missing a core grade is refused.
        missing_diesel = xml.replace("超級柴油".encode("utf-8"), "未知油品".encode("utf-8"))
        with self.assertRaises(ValueError):
            MOD.parse_tw_xml(missing_diesel, fetched_at)

    def test_tw_build_writes_list_price_count_and_falls_back_on_error(self):
        fetched_at = 1_798_934_400
        full_xml = """<?xml version="1.0" encoding="utf-8"?>
<Dataset>
  <Table><型別名稱>汽柴油零售</型別名稱><產品名稱>92無鉛汽油</產品名稱><銷售對象>一般自用客戶</銷售對象><交貨地點>中油自營站</交貨地點><計價單位>元/ 公升</計價單位><參考牌價_金額>31.2</參考牌價_金額><牌價生效日期>1151228</牌價生效日期></Table>
  <Table><型別名稱>汽柴油零售</型別名稱><產品名稱>95無鉛汽油</產品名稱><銷售對象>一般自用客戶</銷售對象><交貨地點>中油自營站</交貨地點><計價單位>元/ 公升</計價單位><參考牌價_金額>32.7</參考牌價_金額><牌價生效日期>1151228</牌價生效日期></Table>
  <Table><型別名稱>汽柴油零售</型別名稱><產品名稱>98無鉛汽油</產品名稱><銷售對象>一般自用客戶</銷售對象><交貨地點>中油自營站</交貨地點><計價單位>元/ 公升</計價單位><參考牌價_金額>34.7</參考牌價_金額><牌價生效日期>1151228</牌價生效日期></Table>
  <Table><型別名稱>汽柴油零售</型別名稱><產品名稱>超級柴油</產品名稱><銷售對象>一般自用客戶</銷售對象><交貨地點>中油自營站</交貨地點><計價單位>元/ 公升</計價單位><參考牌價_金額>29.9</參考牌價_金額><牌價生效日期>1151228</牌價生效日期></Table>
</Dataset>""".encode("utf-8")
        future_only_xml = full_xml.replace(b"1151228", b"1160104")
        mode = "ok"
        orig_get = MOD.http_get
        orig_fetch_tw = MOD.FETCHERS["tw"]

        def fake_get(url, **kwargs):
            if mode == "fail":
                raise OSError("tw down")
            if mode == "future":
                return {}, future_only_xml
            return {}, full_xml

        def gated_fetch_tw(ts):
            if mode == "drop":
                return {
                    "country": "tw",
                    "currency": "TWD",
                    "fetchedAt": ts,
                    "sourceUpdatedAt": ts,
                    "stations": [],
                    "listPrices": [
                        {"grade": "diesel", "price": 29.9, "at": ts},
                        {"grade": "petrol92", "price": 31.2, "at": ts},
                    ],
                }
            return orig_fetch_tw(ts)

        MOD.http_get = fake_get
        MOD.FETCHERS["tw"] = gated_fetch_tw
        try:
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                d1 = root / "d1"
                d2 = root / "d2"
                d3 = root / "d3"
                d4 = root / "d4"
                m1 = MOD.build(["tw"], d1, None, now_epoch=fetched_at)
                entry = m1["countries"][0]
                self.assertEqual("tw", entry["country"])
                self.assertEqual("TWD", entry["currency"])
                self.assertEqual(4, entry["listPriceCount"])

                # Dropping listPrices from 4 to 2 (< 70%) triggers fallback to the 4-price previous file.
                mode = "drop"
                m2 = MOD.build(["tw"], d2, d1, now_epoch=fetched_at + 1800)
                self.assertEqual(entry["file"], m2["countries"][0]["file"])
                self.assertEqual(4, m2["countries"][0]["listPriceCount"])

                # Fetch error also keeps the 4-price previous file.
                mode = "fail"
                m3 = MOD.build(["tw"], d3, d1, now_epoch=fetched_at + 3600)
                self.assertEqual(entry["file"], m3["countries"][0]["file"])
                self.assertEqual(4, m3["countries"][0]["listPriceCount"])

                # Pre-announced future-only rows (2027-01-03 18:00+08:00, 6 h before 1160104 midnight) keep the 4-price previous file.
                mode = "future"
                m4 = MOD.build(["tw"], d4, d1, now_epoch=fetched_at + 10 * 3600)
                self.assertEqual(entry["file"], m4["countries"][0]["file"])
                self.assertEqual(4, m4["countries"][0]["listPriceCount"])
        finally:
            MOD.http_get = orig_get
            MOD.FETCHERS["tw"] = orig_fetch_tw


if __name__ == "__main__":
    unittest.main()
