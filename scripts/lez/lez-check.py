#!/usr/bin/env python3
"""Self-tests for scripts/lez/build-lez.py."""
from __future__ import annotations

import importlib.util
import pathlib
import sys
import unittest

HERE = pathlib.Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("build_lez", HERE / "build-lez.py")
assert SPEC and SPEC.loader
build_lez = importlib.util.module_from_spec(SPEC)
sys.modules["build_lez"] = build_lez
SPEC.loader.exec_module(build_lez)


def _uba_row(
    state: str,
    city: str,
    status: str,
    col4: str = "-",
    href: str = "",
    repeal_date: str = "-",
) -> str:
    link = f'<a href="{href}">Link</a>' if href else ""
    return (
        f"<tr><td></td><td>{state}</td><td>{city}</td><td>{status}</td>"
        f"<td>{col4}</td><td>-</td><td>-</td><td>{repeal_date}</td><td>{link}</td></tr>"
    )


def _sample_uba_html() -> str:
    rows = [
        "<tr><th></th><th>Bundesland</th><th>Ort</th><th>Status</th><th>Stufe 1</th><th>Stufe 2</th><th>Stufe 3</th><th>Aufhebung</th><th>Link</th></tr>",
        _uba_row("Berlin", "Berlin", "aktiv", "01.01.2010", "https://berlin.example/lez"),
        _uba_row("Bayern", "München", "aktiv", "01.10.2012", "https://bayern.example/uwz"),
        _uba_row("Baden-Württemberg", "Stuttgart", "aktiv", "01.01.2012", "https://bw.example/uwz"),
        _uba_row("Hessen", "Frankfurt a.M.", "aktiv", "01.01.2012", "https://hessen.example/uwz"),
        _uba_row("Baden-Württemberg", "Karlsruhe", "aufgehoben", "01.01.2013", repeal_date="01.03.2023"),
        _uba_row("Bayern", "Neu-Ulm", "aufgehoben", "01.11.2009", repeal_date="04.06.2024"),
    ]
    # Add filler active & repealed rows to satisfy minimum count checks
    for i in range(18):
        rows.append(_uba_row("NRW", f"Stadt{i}", "aktiv", "01.07.2014", "https://nrw.example/uwz"))
    for i in range(10):
        rows.append(_uba_row("BW", f"AltStadt{i}", "aufgehoben", "01.01.2013", repeal_date="01.01.2024"))
    rows.extend(
        [
            _uba_row(
                "Bayern",
                "München - Gebiet der Umweltzone München",
                "Zonale Durchfahrtsbeschränkung",
                "Diesel (außer Lieferverkehr) erst ab Euro 5/VI frei",
                "https://stadt.muenchen.de/infos/umweltzone-muenchen.html",
            ),
            _uba_row(
                "Baden-Württemberg",
                'Stuttgart - Gebiet der "kleinen Umweltzone"',
                "Zonale Durchfahrtsbeschränkung",
                "alle Fahrzeuge mit Dieselmotoren bis Euro 5/V",
                "https://www.stuttgart.de/diesel-verkehrsverbot",
            ),
            _uba_row(
                "Baden-Württemberg",
                "Stuttgart - Gebiet der Umweltzone Stuttgart",
                "Zonale Durchfahrtsbeschränkung",
                "alle Fahrzeuge mit Dieselmotoren bis Euro 4/IV",
                "https://www.stuttgart.de/diesel-verkehrsverbot",
            ),
            _uba_row(
                "Hessen",
                'Darmstadt - Abschnitt "Heinrichstraße"',
                "Streckenbezogene Durchfahrtsbeschränkung",
                "alle Fahrzeuge mit Dieselmotoren bis Euro 5/V und Pkw mit Ottomotoren bis Euro 2",
                "https://www.darmstadt.de/umwelt",
            ),
        ]
    )
    return "<html><body><table>" + "\n".join(rows) + "</table></body></html>"


def _box_ring(west: float, south: float, east: float, north: float) -> list[dict]:
    return [
        {"lon": west, "lat": south},
        {"lon": east, "lat": south},
        {"lon": east, "lat": north},
        {"lon": west, "lat": north},
        {"lon": west, "lat": south},
    ]


class BuildLezTests(unittest.TestCase):
    def test_uba_parser_extracts_active_repealed_and_diesel_bans(self) -> None:
        uba = build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")
        self.assertIn("muenchen", uba.active_cities)
        self.assertIn("berlin", uba.active_cities)
        self.assertIn("karlsruhe", uba.repealed_cities)
        self.assertEqual(5, uba.munich_diesel_min)
        self.assertEqual(5, uba.stuttgart_diesel_min)
        self.assertEqual(6, uba.stuttgart_inner_diesel_min)
        self.assertEqual(6, uba.darmstadt_diesel_min)
        self.assertEqual(3, uba.darmstadt_petrol_min)

    def test_uba_parser_fails_loudly_on_shape_drift(self) -> None:
        with self.assertRaises(RuntimeError):
            build_lez.parse_uba_html("<html><body><table><tr><td>Broken</td></tr></table></body></html>", "2027-01-02")

    def test_osm_euro_expression_parses_brussels_and_darmstadt(self) -> None:
        brussels_expr = (
            "yes @ (fuel=electric OR fuel=hydrogen); permit @ ("
            "((fuel=diesel OR fuel=diesel_hybrid) AND emissions<euro_6) OR "
            "((fuel=petrol OR fuel=petrol_hybrid OR fuel=lpg OR fuel=cng) AND emissions<euro_3))"
        )
        rules = build_lez._parse_euro_rules(brussels_expr)
        self.assertIsNone(rules.no_diesel_min)
        self.assertIsNone(rules.no_petrol_min)
        self.assertEqual(6, rules.permit_diesel_min)
        self.assertEqual(3, rules.permit_petrol_min)
        self.assertIsNone(rules.permit_other_min)
        self.assertFalse(rules.zero_emission)

        # yes @ (...) exemption clauses must never become a ban or permit requirement
        mixed_expr = (
            "no @ (emissions <= euro_4); "
            "yes @ (emissions <= euro_4 AND disabled); "
            "destination @ (emissions <= euro_4 AND permit)"
        )
        mixed_rules = build_lez._parse_euro_rules(mixed_expr)
        self.assertEqual(5, mixed_rules.no_other_min)
        self.assertIsNone(mixed_rules.permit_other_min)

        d2, p2, o2, _, _ = build_lez._parse_euro_expr(
            "no @ (fuel=diesel AND emissions <= euro_5, fuel=petrol AND emissions <= euro_2)"
        )
        self.assertEqual(6, d2)
        self.assertEqual(3, p2)
        self.assertIsNone(o2)

    def test_brussels_overpass_permit_sets_flag_never_ban(self) -> None:
        uba = build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")
        overpass = {
            "elements": [
                {
                    "type": "relation",
                    "id": 7966939,
                    "tags": {
                        "boundary": "low_emission_zone",
                        "name": "Zone de basses émissions Bruxelles - Lage-emissiezone Brussel",
                        "motor_vehicle:conditional": (
                            "yes @ (fuel=electric OR fuel=hydrogen); permit @ ("
                            "((fuel=diesel OR fuel=diesel_hybrid) AND emissions<euro_6) OR "
                            "((fuel=petrol OR fuel=lpg) AND emissions<euro_3))"
                        ),
                    },
                    "members": [{"type": "way", "ref": 1, "role": "outer", "geometry": _box_ring(4.3, 50.8, 4.4, 50.9)}],
                }
            ]
        }
        zones = build_lez.parse_overpass_zones(overpass, uba, "2026-12-29")
        brussels = zones[0]
        self.assertIn("permit_non_compliant", brussels.flags)
        self.assertEqual(6, brussels.diesel_min_euro)
        self.assertEqual(3, brussels.petrol_min_euro)
        self.assertIn("Pass needed", brussels.rule_note)

    def test_fr_aires_keeps_all_critair_categories_and_future_phases(self) -> None:
        ring = [[[4.8, 45.7], [4.9, 45.7], [4.9, 45.8], [4.8, 45.8], [4.8, 45.7]]]
        aires = {
            "features": [
                {
                    "properties": {
                        "id": "200046977-ZFE-001",
                        "vp_critair": "V3",
                        "vul_critair": "V3",
                        "pl_critair": "V3",
                        "vp_horaires": "24/7",
                        "date_debut": "2025-01-01",
                        "date_fin": None,
                        "url_site_information": "https://grandlyon.example/zfe",
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring},
                },
                {
                    "properties": {
                        "id": "246700488-ZFE-002",
                        "vp_critair": "V4",
                        "vul_critair": "V3",
                        "pl_critair": "V2",
                        "pl_horaires": "24/7",
                        "date_debut": "2024-01-01",
                        "date_fin": None,
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring},
                },
                {
                    "properties": {
                        "id": "246700488-ZFE-003",
                        "vp_critair": "V3",
                        "vul_critair": "V2",
                        "pl_critair": "V1",
                        "date_debut": "2027-01-01",
                        "date_fin": None,
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring},
                },
                {
                    "properties": {
                        "id": "242100410-ZFE-001",
                        "vp_critair": "NC",
                        "date_debut": "2025-01-01",
                        "date_fin": "2025-12-31",
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring},
                },
                # 3 filler active zones to satisfy minimum feature count
                *[
                    {
                        "properties": {
                            "id": f"20000000{i}-ZFE-001",
                            "vp_critair": "V4",
                            "vul_critair": "V4",
                            "pl_critair": "V4",
                            "date_debut": "2024-01-01",
                        },
                        "geometry": {"type": "Polygon", "coordinates": ring},
                    }
                    for i in range(4)
                ],
            ]
        }
        zfe_csv = "siren;code;epci_principal\n200046977;LYON;Métropole de Lyon\n246700488;STRAS;Eurométropole de Strasbourg\n"
        zones = build_lez.parse_fr_aires(aires, zfe_csv, "2026-12-29")
        by_id = {z.zone_id: z for z in zones}
        self.assertIn("fr:200046977-ZFE-001", by_id)
        self.assertEqual("crit_air:2", by_id["fr:200046977-ZFE-001"].sticker)
        self.assertNotIn("fr:242100410-ZFE-001", by_id)
        # Active AND future phases of Strasbourg are both kept with non-overlapping validity dates and all 3 categories
        self.assertIn("fr:246700488-ZFE-002", by_id)
        self.assertIn("fr:246700488-ZFE-003", by_id)
        self.assertEqual("crit_air:vp=3,vul=2,pl=1", by_id["fr:246700488-ZFE-002"].sticker)
        self.assertEqual("2026-12-31", by_id["fr:246700488-ZFE-002"].valid_to)
        self.assertEqual("crit_air:vp=2,vul=1,pl=0", by_id["fr:246700488-ZFE-003"].sticker)
        self.assertEqual("2027-01-01", by_id["fr:246700488-ZFE-003"].valid_from)

    def test_fr_aires_phase_dates_are_checked_and_both_open_ends_are_open(self) -> None:
        ring = [[[4.35, 45.40], [4.45, 45.40], [4.45, 45.48], [4.35, 45.48], [4.35, 45.40]]]

        def feature(zid: str, date_debut: object, date_fin: object) -> dict:
            return {
                "properties": {
                    "id": zid,
                    "vp_critair": "V3",
                    "vul_critair": "V3",
                    "pl_critair": "V3",
                    "date_debut": date_debut,
                    "date_fin": date_fin,
                },
                "geometry": {"type": "Polygon", "coordinates": ring},
            }

        fillers = [feature(f"20000000{i}-ZFE-001", "2024-01-01", None) for i in range(4)]
        good = {
            "features": [
                # A 9999-12-31 end is as open as 2999-12-31: no literal valid_to, and the next phase still cuts it.
                feature("244200770-ZFE-002", "2025-01-01T00:00:00Z", "9999-12-31"),
                feature("244200770-ZFE-003", "2027-01-01", "2999-12-31"),
                feature("243300316-ZFE-001", "2025-01-01", "9999-12-31"),
                *fillers,
            ]
        }
        by_id = {z.zone_id: z for z in build_lez.parse_fr_aires(good, "siren;code;epci_principal\n", "2026-12-29")}
        self.assertEqual("2025-01-01", by_id["fr:244200770-ZFE-002"].valid_from)
        self.assertEqual("2026-12-31", by_id["fr:244200770-ZFE-002"].valid_to)
        self.assertEqual("2027-01-01", by_id["fr:244200770-ZFE-003"].valid_from)
        self.assertEqual("", by_id["fr:244200770-ZFE-003"].valid_to)
        self.assertEqual("", by_id["fr:243300316-ZFE-001"].valid_to)

        for field_name, bad_value, phase in (
            ("date_debut", "01/06/2027", "future"),
            ("date_debut", "2027-02-30", "future"),
            ("date_debut", "2025-01-01xyz", "active"),
            ("date_fin", "pending", "active"),
            ("date_fin", True, "active"),
            ("date_fin", 20271231, "active"),
        ):
            zid = "244200770-ZFE-009"
            dates = {"date_debut": "2027-01-01" if phase == "future" else "2025-01-01", "date_fin": None}
            dates[field_name] = bad_value
            bad = {
                "features": [
                    feature("244200770-ZFE-002", "2025-01-01", "2999-12-31"),
                    feature(zid, dates["date_debut"], dates["date_fin"]),
                    *fillers,
                ]
            }
            with self.subTest(field=field_name, value=bad_value):
                with self.assertRaisesRegex(RuntimeError, f"France ZFE zone '{zid}' has malformed '{field_name}' date"):
                    build_lez.parse_fr_aires(bad, "siren;code;epci_principal\n", "2026-12-29")

    def test_ndw_xml_extracts_extended_euro_and_m1_vs_n1(self) -> None:
        # Build minimal DATEX II XML with 20 zones including Milieuzone Amsterdam (euro5) & Den Haag (_extendedValue=euro4) & ZE Amsterdam (n1)
        def zone_xml(idx: int, name: str, euro_attr: str, cat: str, fuel: str, extra_pos: str = "52.37 4.89 52.38 4.89 52.38 4.91 52.37 4.91 52.37 4.89") -> str:
            euro_el = (
                f'<com:emissionClassificationEuro _extendedValue="{euro_attr}">_extended</com:emissionClassificationEuro>'
                if euro_attr == "euro4"
                else f"<com:emissionClassificationEuro>{euro_attr}</com:emissionClassificationEuro>"
            )
            return f"""
            <cz:urbanVehicleAccessRegulation id="NDW11_{idx}">
              <cz:name><com:values><com:value lang="nl">{name}</com:value></com:values></cz:name>
              <cz:status>active</cz:status>
              <cz:urlForFurtherInformation>https://example.nl/{idx}</cz:urlForFurtherInformation>
              <cz:trafficRegulationOrder id="TRO_{idx}">
                <tro:trafficRegulation id="TR_{idx}">
                  <tro:condition xsi:type="tro:ConditionSet" id="CS_{idx}">
                    <tro:conditions xsi:type="tro:LocationCondition" id="AREA_{idx}">
                      <tro:locationByOrder xsi:type="loc:AreaLocation">
                        <loc:gmlPolygon><loc:exterior><loc:posList>{extra_pos}</loc:posList></loc:exterior></loc:gmlPolygon>
                      </tro:locationByOrder>
                    </tro:conditions>
                    <tro:conditions xsi:type="tro:VehicleCondition" id="restriction_VC_{idx}">
                      <tro:vehicleCharacteristics>
                        <com:fuelType>{fuel}</com:fuelType>
                        <com:_vehicleCharacteristicsExtension><com:vehicleCharacteristicsExtended><comx:regulatedCharacteristics><comx:euVehicleCategory>{cat}</comx:euVehicleCategory></comx:regulatedCharacteristics></com:vehicleCharacteristicsExtended></com:_vehicleCharacteristicsExtension>
                      </tro:vehicleCharacteristics>
                    </tro:conditions>
                    <tro:conditions xsi:type="tro:ConditionSet" id="1_VCECVAC_CS_{idx}">
                      <tro:conditions xsi:type="tro:VehicleCondition" id="VC_{idx}">
                        <tro:vehicleCharacteristics><com:_vehicleCharacteristicsExtension><com:vehicleCharacteristicsExtended><comx:regulatedCharacteristics><comx:euVehicleCategory>{cat}</comx:euVehicleCategory></comx:regulatedCharacteristics></com:vehicleCharacteristicsExtended></com:_vehicleCharacteristicsExtension></tro:vehicleCharacteristics>
                      </tro:conditions>
                      <tro:conditions xsi:type="tro:VehicleCondition" id="EC_{idx}">
                        <tro:vehicleCharacteristics><com:emissions>{euro_el}</com:emissions></tro:vehicleCharacteristics>
                      </tro:conditions>
                      <tro:conditions xsi:type="tro:ValidityCondition" id="VAL_{idx}">
                        <tro:validityByOrder><com:validityTimeSpecification><com:overallStartTime>2025-01-01T00:00:00</com:overallStartTime><com:overallEndTime>2026-12-31T23:59:59</com:overallEndTime></com:validityTimeSpecification></tro:validityByOrder>
                      </tro:conditions>
                    </tro:conditions>
                  </tro:condition>
                </tro:trafficRegulation>
              </cz:trafficRegulationOrder>
            </cz:urbanVehicleAccessRegulation>"""

        items = [
            zone_xml(1, "Milieuzone Amsterdam", "euro5", "m1", "diesel"),
            zone_xml(2, "LEZ Den Haag", "euro4", "m1", "diesel"),
            zone_xml(3, "ZE Amsterdam", "euro5", "n1", "battery"),
        ] + [zone_xml(10 + i, f"ZE City {i}", "euro5", "n1", "battery") for i in range(18)]

        xml_doc = (
            '<mc:messageContainer xmlns:mc="http://datex2.eu/schema/3/messageContainer" '
            'xmlns:cz="http://datex2.eu/schema/3/controlledZone" '
            'xmlns:com="http://datex2.eu/schema/3/common" '
            'xmlns:tro="http://datex2.eu/schema/3/trafficRegulation" '
            'xmlns:loc="http://datex2.eu/schema/3/locationReferencing" '
            'xmlns:comx="http://datex2.eu/schema/3/commonExtension" '
            'xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">'
            + "".join(items)
            + "</mc:messageContainer>"
        ).encode("utf-8")

        zones = build_lez.parse_ndw_xml(xml_doc, "2026-12-29")
        by_name = {z.name: z for z in zones}
        self.assertEqual(5, by_name["Milieuzone Amsterdam"].diesel_min_euro)
        self.assertEqual(4, by_name["LEZ Den Haag"].diesel_min_euro)
        self.assertIn("van_only", by_name["ZE Amsterdam"].flags)
        self.assertIn("zero_emission", by_name["ZE Amsterdam"].flags)
        self.assertEqual([(5, "2025-01-01", "2026-12-31")], by_name["ZE Amsterdam"].exemptions)

    def test_repealed_german_zone_still_in_osm_stays_and_munich_gets_uba_rule(self) -> None:
        uba = build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")
        overpass = {
            "elements": [
                {
                    "type": "relation",
                    "id": 4016166,
                    "tags": {"boundary": "low_emission_zone", "access": "green_sticker_germany", "name": "Umweltzone München"},
                    "members": [{"type": "way", "ref": 1, "role": "outer", "geometry": _box_ring(11.5, 48.1, 11.6, 48.2)}],
                },
                {
                    "type": "relation",
                    "id": 999999,
                    "tags": {"boundary": "low_emission_zone", "access": "green_sticker_germany", "name": "Umweltzone Karlsruhe"},
                    "members": [{"type": "way", "ref": 2, "role": "outer", "geometry": _box_ring(8.3, 49.0, 8.4, 49.1)}],
                },
            ]
        }
        zones = build_lez.parse_overpass_zones(overpass, uba, "2026-12-29")
        names = [z.name for z in zones]
        self.assertIn("Umweltzone München", names)
        # UBA repealed Karlsruhe, but the build never drops a zone OpenStreetMap still has.
        self.assertIn("karlsruhe", uba.repealed_cities)
        self.assertIn("Umweltzone Karlsruhe", names)
        munich = next(z for z in zones if z.name == "Umweltzone München")
        self.assertEqual(5, munich.diesel_min_euro)
        self.assertEqual("de_green", munich.sticker)
        self.assertEqual("Umweltbundesamt + OpenStreetMap", munich.source)

    def test_uba_active_city_without_link_stays_active_and_gets_green_sticker(self) -> None:
        html_src = _sample_uba_html().replace(
            "</table></body>",
            _uba_row("NRW", "LinkloseStadt", "aktiv", "01.01.2015", href="/relative/link")
            + _uba_row("BW", "LinkloseStadt", "aufgehoben", "01.01.2010", repeal_date="01.01.2024")
            + "</table></body>",
        )
        uba = build_lez.parse_uba_html(html_src, "2027-01-02")
        self.assertIn("linklosestadt", uba.active_cities)
        self.assertEqual("", uba.active_cities["linklosestadt"])
        self.assertNotIn("linklosestadt", uba.repealed_cities)
        overpass = {
            "elements": [
                {
                    "type": "way",
                    "id": 4444,
                    "tags": {"boundary": "low_emission_zone", "name": "Umweltzone LinkloseStadt"},
                    "geometry": _box_ring(7.1, 51.2, 7.2, 51.3),
                }
            ]
        }
        zones = build_lez.parse_overpass_zones(overpass, uba, "2027-01-02")
        self.assertEqual(1, len(zones))
        self.assertEqual("de_green", zones[0].sticker)
        self.assertEqual("24/7", zones[0].hours)
        self.assertEqual("Umweltbundesamt + OpenStreetMap", zones[0].source)
        self.assertEqual("", zones[0].url)

    def test_english_frankfurt_name_matches_uba_and_semicolon_urls_clean(self) -> None:
        uba = build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")
        overpass = {
            "elements": [
                {
                    "type": "relation",
                    "id": 7538499,
                    "tags": {
                        "boundary": "low_emission_zone",
                        "name": "Umweltzone Frankfurt am Main",
                        "name:en": "Low Emission Zone Frankfurt",
                        "website": "https://frankfurt.example/lez;https://frankfurt.example/extra.pdf",
                    },
                    "members": [{"type": "way", "ref": 1, "role": "outer", "geometry": _box_ring(8.6, 50.09, 8.7, 50.15)}],
                },
            ]
        }
        zones = build_lez.parse_overpass_zones(overpass, uba, "2026-12-29")
        frankfurt = zones[0]
        self.assertEqual("de_green", frankfurt.sticker)
        self.assertFalse("unknown" in frankfurt.flags)
        self.assertEqual("https://frankfurt.example/lez", frankfurt.url)
        self.assertEqual("Umweltbundesamt + OpenStreetMap", frankfurt.source)

    def test_osm_drops_prices_car_parks_toll_plazas_and_keeps_empty_hours(self) -> None:
        uba = build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")
        overpass = {
            "elements": [
                {
                    "type": "relation",
                    "id": 3045928,
                    "tags": {
                        "type": "toll",
                        "name": "London Congestion Charge",
                        "charge:motor_vehicle": "15.00 GBP/day",
                        "fee:conditional": "yes @ (Mo-Fr 07:00-18:00; Sa-Su,PH 12:00-18:00); no @ (Dec 25-Jan 1)",
                    },
                    "members": [{"type": "way", "ref": 1, "role": "outer", "geometry": _box_ring(-0.14, 51.49, -0.07, 51.53)}],
                },
                {
                    "type": "way",
                    "id": 770591846,
                    "tags": {
                        "boundary": "low_emission_zone",
                        "name": "Birmingham Clean Air Zone",
                        "opening_hours": "24/7",
                        "charge:motor_vehicle:conditional": "£8 per day @ (fuel=petrol AND emissions<euro_4);£8 per day @ (fuel=diesel AND emissions<euro_6)",
                    },
                    "geometry": _box_ring(-1.92, 52.46, -1.87, 52.50),
                },
                {
                    "type": "relation",
                    "id": 9979634,
                    "tags": {
                        "boundary": "low_emission_zone",
                        "name": "Zone Environnementale Grand Paris",
                        "access:note": "crit'air>=2",
                        "website": "https://www.zonefaiblesemissionsmetropolitaine.fr/",
                    },
                    "members": [{"type": "way", "ref": 2, "role": "outer", "geometry": _box_ring(2.2, 48.8, 2.45, 48.92)}],
                },
                {
                    "type": "relation",
                    "id": 10625175,
                    "tags": {
                        "type": "toll",
                        "name": "SM City Dasmariñas Overnight Charge",
                        "charge": "200 PHP/day",
                        "fee": "Mo-Su 01:00-06:00",
                    },
                    "members": [{"type": "way", "ref": 3, "role": "outer", "geometry": _box_ring(120.955, 14.300, 120.958, 14.303)}],
                },
                {
                    "type": "relation",
                    "id": 3283262,
                    "tags": {
                        "type": "toll",
                        "name": "Balintawak Toll Plaza",
                    },
                    "members": [{"type": "way", "ref": 4, "role": "outer", "geometry": _box_ring(121.000, 14.656, 121.002, 14.657)}],
                },
            ]
        }
        zones = {z.zone_id: z for z in build_lez.parse_overpass_zones(overpass, uba, "2026-12-29")}
        self.assertIn("osm:r3045928", zones)
        london = zones["osm:r3045928"]
        self.assertEqual("", london.charge)
        self.assertNotIn("15.00", london.rule_note)
        self.assertNotIn("unknown", london.flags)
        self.assertEqual("Mo-Fr 07:00-18:00; Sa-Su,PH 12:00-18:00", london.hours)
        self.assertEqual("", london.url)

        birm = zones["osm:w770591846"]
        self.assertEqual("", birm.charge)
        self.assertIn("charge_non_compliant", birm.flags)
        self.assertNotIn("£8", birm.rule_note)

        paris = zones["osm:r9979634"]
        self.assertEqual("", paris.hours)

        self.assertNotIn("osm:r10625175", zones)
        self.assertNotIn("osm:r3283262", zones)

    def test_fr_aires_bnzfe_banned_threshold_maps_to_max_allowed_and_missing_hours_stay_empty(self) -> None:
        ring = [[[4.8, 45.7], [4.9, 45.7], [4.9, 45.8], [4.8, 45.8], [4.8, 45.7]]]
        aires = {
            "features": [
                {
                    "properties": {
                        "id": "200046977-ZFE-001",
                        "vp_critair": "V3",
                        "vul_critair": "V3",
                        "pl_critair": "V3",
                        "vp_horaires": "24/7",
                        "date_debut": "2025-01-01",
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring},
                },
                {
                    "properties": {
                        "id": "200011773-ZFE-001",
                        "vp_critair": "NC",
                        "vul_critair": "NC",
                        "pl_critair": "NC",
                        "vp_horaires": "NC",
                        "date_debut": "2025-01-01",
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring},
                },
                *[
                    {
                        "properties": {
                            "id": f"20000000{i}-ZFE-001",
                            "vp_critair": "V4",
                            "vul_critair": "V4",
                            "pl_critair": "V4",
                            "date_debut": "2024-01-01",
                        },
                        "geometry": {"type": "Polygon", "coordinates": ring},
                    }
                    for i in range(4)
                ],
            ]
        }
        zfe_csv = "siren;code;epci_principal\n200046977;LYON;Métropole de Lyon\n"
        by_id = {z.zone_id: z for z in build_lez.parse_fr_aires(aires, zfe_csv, "2026-12-29")}
        # V3 bans Crit'Air 3 -> max allowed is Crit'Air 2
        self.assertEqual("crit_air:2", by_id["fr:200046977-ZFE-001"].sticker)
        # NC horaires must stay empty, never become 24/7
        self.assertEqual("", by_id["fr:200011773-ZFE-001"].hours)

    def test_excluded_motorways_table_has_official_urls_quotes_and_dates(self) -> None:
        self.assertGreaterEqual(len(build_lez.EXCLUDED_MOTORWAYS_BY_ZONE), 3)
        for prefix, rule in build_lez.EXCLUDED_MOTORWAYS_BY_ZONE:
            self.assertTrue(prefix)
            self.assertTrue(rule.official_url.startswith("https://"), f"{prefix}: {rule.official_url}")
            self.assertTrue(rule.quote.strip(), f"{prefix}: missing quote")
            self.assertRegex(rule.quote_date, r"^\d{4}-\d{2}-\d{2}$", f"{prefix}: {rule.quote_date}")
            self.assertTrue(rule.note.strip(), prefix)
            self.assertTrue(rule.refs, prefix)
        self.assertTrue(build_lez.DEFAULT_CUTS_PATH.exists())
        parsed = build_lez.parse_excluded_cuts_tsv(build_lez.DEFAULT_CUTS_PATH.read_text("utf-8"))
        self.assertEqual({p for p, _ in build_lez.EXCLUDED_MOTORWAYS_BY_ZONE}, set(parsed.keys()))

        # A row without a quote must fail validation even when all W cut lines are present.
        raw_cuts = build_lez.DEFAULT_CUTS_PATH.read_text("utf-8")
        bad_lines = []
        for line in raw_cuts.splitlines():
            f = line.split("\t")
            if f[0] == "S" and f[1] == "osm:r14980":
                f[4] = ""
                bad_lines.append("\t".join(f))
            else:
                bad_lines.append(line)
        with self.assertRaisesRegex(RuntimeError, "missing url/date/quote"):
            build_lez.parse_excluded_cuts_tsv("\n".join(bad_lines) + "\n")

    def test_berlin_rebuild_cuts_a100_and_free_to_free_links_but_keeps_city_exits_and_parallel_streets(self) -> None:
        uba = build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")
        overpass = {
            "elements": [
                {
                    "type": "relation",
                    "id": 14980,
                    "tags": {"boundary": "low_emission_zone", "access": "green_sticker_germany", "name": "Berlin Environmental Zone"},
                    "members": [{"type": "way", "ref": 1, "role": "outer", "geometry": _box_ring(13.28, 52.47, 13.46, 52.55)}],
                }
            ]
        }
        zones = build_lez.parse_overpass_zones(overpass, uba, "2026-12-31")
        motorways = {
            "elements": [
                {
                    "type": "way",
                    "id": 1001,
                    "tags": {"highway": "motorway", "ref": "A 100", "lanes": "3"},
                    "geometry": [{"lon": 13.300, "lat": 52.460}, {"lon": 13.305, "lat": 52.482}],
                },
                {
                    "type": "way",
                    "id": 1002,
                    "tags": {"highway": "motorway", "lanes": "3"},
                    "geometry": [{"lon": 13.305, "lat": 52.482}, {"lon": 13.315, "lat": 52.486}],
                },
                # Free-to-free interchange link between two A 100 segments -> cut
                {
                    "type": "way",
                    "id": 1003,
                    "tags": {"highway": "motorway_link", "lanes": "1"},
                    "geometry": [{"lon": 13.305, "lat": 52.482}, {"lon": 13.310, "lat": 52.484}, {"lon": 13.315, "lat": 52.486}],
                },
                # Slip road exiting into a city street -> NOT cut
                {
                    "type": "way",
                    "id": 1004,
                    "tags": {"highway": "motorway_link", "lanes": "1"},
                    "geometry": [{"lon": 13.315, "lat": 52.486}, {"lon": 13.320, "lat": 52.489}],
                },
            ]
        }
        build_lez.apply_excluded_motorways_from_network(zones, motorways)
        berlin = zones[0]

        self.assertFalse(build_lez._zone_contains(berlin, 13.305, 52.482))
        self.assertFalse(build_lez._zone_contains(berlin, 13.310, 52.484))
        # Slip road ending in the city stays inside the zone.
        self.assertTrue(build_lez._zone_contains(berlin, 13.319, 52.4884))
        # A parallel city street ~16 m north-west of A 100 stays inside (half-width <= 9 m).
        self.assertTrue(build_lez._zone_contains(berlin, 13.30482, 52.48210))
        self.assertTrue(build_lez._zone_contains(berlin, 13.41, 52.52))

    def test_saint_etienne_and_london_exclusions_keep_included_roads_inside(self) -> None:
        uba = build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")
        overpass = {
            "elements": [
                {
                    "type": "relation",
                    "id": 3937563,
                    "tags": {"boundary": "low_emission_zone", "name": "London Low Emission Zone"},
                    "members": [{"type": "way", "ref": 2, "role": "outer", "geometry": _box_ring(-0.55, 51.40, -0.35, 51.60)}],
                },
            ]
        }
        zones = build_lez.parse_overpass_zones(overpass, uba, "2026-12-31")
        st_etienne = build_lez.ZoneRecord(
            zone_id="fr:244200770-ZFE-002",
            country="FR",
            name="Saint-Étienne Métropole",
            kind="lez",
            flags=set(),
            diesel_min_euro=None,
            petrol_min_euro=None,
            other_min_euro=None,
            sticker="crit_air:5",
            weight_min_tonnes=None,
            charge="",
            hours="24/7",
            valid_from="2025-01-01",
            valid_to="",
            source="transport.data.gouv.fr",
            checked_date="2026-12-31",
            url="https://www.saint-etienne-metropole.fr/",
            rule_note="",
            polygons=build_lez._geojson_geom_to_polygons(
                {"type": "Polygon", "coordinates": [[[4.35, 45.40], [4.45, 45.40], [4.45, 45.48], [4.35, 45.48], [4.35, 45.40]]]}
            ),
        )
        zones.append(st_etienne)
        motorways = {
            "elements": [
                {
                    "type": "way",
                    "id": 3001,
                    "tags": {"highway": "motorway", "ref": "M25"},
                    "geometry": [{"lon": -0.50, "lat": 51.45}, {"lon": -0.50, "lat": 51.55}],
                },
                {
                    "type": "way",
                    "id": 3002,
                    "tags": {"highway": "motorway", "ref": "M4"},
                    "geometry": [{"lon": -0.50, "lat": 51.50}, {"lon": -0.40, "lat": 51.50}],
                },
                {
                    "type": "way",
                    "id": 3003,
                    "tags": {"highway": "motorway_link"},
                    "geometry": [{"lon": -0.50, "lat": 51.50}, {"lon": -0.49, "lat": 51.505}],
                },
                {
                    "type": "way",
                    "id": 4001,
                    "tags": {"highway": "trunk", "ref": "M 201"},
                    "geometry": [{"lon": 4.37, "lat": 45.42}, {"lon": 4.41, "lat": 45.46}],
                },
                {
                    "type": "way",
                    "id": 4002,
                    "tags": {"highway": "trunk", "ref": "N 88"},
                    "geometry": [{"lon": 4.38, "lat": 45.41}, {"lon": 4.43, "lat": 45.44}],
                },
                {
                    "type": "way",
                    "id": 4003,
                    "tags": {"highway": "primary", "ref": "D 3"},
                    "geometry": [{"lon": 4.39, "lat": 45.43}, {"lon": 4.40, "lat": 45.435}],
                },
            ]
        }
        build_lez.apply_excluded_motorways_from_network(zones, motorways)
        by_id = {z.zone_id: z for z in zones}

        self.assertFalse(build_lez._zone_contains(by_id["osm:r3937563"], -0.50, 51.48))
        self.assertTrue(build_lez._zone_contains(by_id["osm:r3937563"], -0.42, 51.50))
        self.assertFalse(build_lez._zone_contains(by_id["fr:244200770-ZFE-002"], 4.39, 45.44))
        self.assertFalse(build_lez._zone_contains(by_id["fr:244200770-ZFE-002"], 4.405, 45.425))
        self.assertTrue(build_lez._zone_contains(by_id["fr:244200770-ZFE-002"], 4.395, 45.4325))

    def test_overpass_errors_do_not_publish_and_small_fragments_stay_preserved(self) -> None:
        import tempfile
        from unittest import mock

        with self.assertRaises(RuntimeError):
            build_lez.validate_overpass_response({"remark": "runtime error: Query timed out", "elements": [{"id": 1}]})
        with self.assertRaises(RuntimeError):
            build_lez.validate_overpass_response({"elements": []})

        # Preserves valid small fragments (< 0.005 km2) and fails loudly if emptied or over-cut.
        z = build_lez.ZoneRecord(
            zone_id="osm:r14980",
            country="DE",
            name="Berlin",
            kind="lez",
            flags=set(),
            diesel_min_euro=None,
            petrol_min_euro=None,
            other_min_euro=None,
            sticker="de_green",
            weight_min_tonnes=None,
            charge="",
            hours="24/7",
            valid_from="",
            valid_to="",
            source="Test",
            checked_date="2026-12-31",
            url="https://example.org/",
            rule_note="",
            polygons=[
                build_lez.RingPolygon(13.30, 52.48, 13.35, 52.53, [(13.30, 52.48), (13.35, 52.48), (13.35, 52.53), (13.30, 52.53)], []),
                # Small 0.002 km2 fragment (~45m x 45m)
                build_lez.RingPolygon(13.40, 52.50, 13.4006, 52.5004, [(13.40, 52.50), (13.4006, 52.50), (13.4006, 52.5004), (13.40, 52.5004)], []),
            ],
        )
        build_lez.apply_excluded_motorways([z], {"osm:r14980": [(9.0, [(13.31, 52.47), (13.31, 52.54)])]})
        self.assertTrue(build_lez._zone_contains(z, 13.4003, 52.5002))

        tiny = build_lez.ZoneRecord(
            zone_id="osm:r14980",
            country="DE",
            name="Berlin",
            kind="lez",
            flags=set(),
            diesel_min_euro=None,
            petrol_min_euro=None,
            other_min_euro=None,
            sticker="de_green",
            weight_min_tonnes=None,
            charge="",
            hours="24/7",
            valid_from="",
            valid_to="",
            source="Test",
            checked_date="2026-12-31",
            url="https://example.org/",
            rule_note="",
            polygons=[
                build_lez.RingPolygon(13.31, 52.48, 13.3101, 52.4801, [(13.31, 52.48), (13.3101, 52.48), (13.3101, 52.4801), (13.31, 52.4801)], []),
            ],
        )
        with self.assertRaises(RuntimeError):
            build_lez.apply_excluded_motorways([tiny], {"osm:r14980": [(15.0, [(13.309, 52.48005), (13.311, 52.48005)])]})

        # When Overpass fails during main(), an existing output file stays untouched.
        with tempfile.TemporaryDirectory() as td:
            out_path = pathlib.Path(td) / "lez.tsv.gz"
            out_path.write_bytes(b"existing-valid-dataset")
            with (
                mock.patch.object(build_lez, "http_get", return_value=b""),
                mock.patch.object(build_lez, "parse_uba_html", return_value=build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")),
                mock.patch.object(build_lez, "fetch_fr_live", return_value=({}, "")),
                mock.patch.object(build_lez, "parse_fr_aires", return_value=[]),
                mock.patch.object(build_lez.gzip, "decompress", return_value=b""),
                mock.patch.object(build_lez, "parse_ndw_xml", return_value=[]),
                mock.patch.object(build_lez.json, "loads", return_value={}),
                mock.patch.object(build_lez, "parse_es_atlas", return_value=([], [])),
                mock.patch.object(
                    build_lez,
                    "parse_uk_ulez",
                    return_value=build_lez.ZoneRecord(
                        zone_id="gb:london-ulez",
                        country="GB",
                        name="London ULEZ",
                        kind="lez",
                        flags=set(),
                        diesel_min_euro=6,
                        petrol_min_euro=4,
                        other_min_euro=None,
                        sticker="",
                        weight_min_tonnes=None,
                        charge="",
                        hours="24/7",
                        valid_from="",
                        valid_to="",
                        source="Test",
                        checked_date="2026-12-31",
                        url="",
                        rule_note="",
                        polygons=[],
                    ),
                ),
                mock.patch.object(build_lez, "fetch_overpass", side_effect=RuntimeError("Overpass 504")),
            ):
                with self.assertRaisesRegex(RuntimeError, "Overpass 504"):
                    build_lez.main(["--reference-lez", "none", "--out", str(out_path)])
            self.assertEqual(b"existing-valid-dataset", out_path.read_bytes())

    def test_bundled_berlin_and_world_cuts_keep_parallel_streets_inside(self) -> None:
        import gzip

        bundled = HERE.parent.parent / "androidApp/src/main/assets/routing/lez.tsv.gz"
        if not bundled.exists():
            self.skipTest("bundled lez.tsv.gz absent")
        zones: list[build_lez.ZoneRecord] = []
        cur: build_lez.ZoneRecord | None = None
        for line in gzip.open(bundled, "rt", encoding="utf-8"):
            f = line.rstrip("\n").split("\t")
            if f[0] == "Z":
                cur = build_lez.ZoneRecord(
                    zone_id=f[1],
                    country=f[2],
                    name=f[3],
                    kind=f[4],
                    flags=set(),
                    diesel_min_euro=None,
                    petrol_min_euro=None,
                    other_min_euro=None,
                    sticker=f[9],
                    weight_min_tonnes=None,
                    charge="",
                    hours="",
                    valid_from="",
                    valid_to="",
                    source="",
                    checked_date="",
                    url="",
                    rule_note="",
                    polygons=[],
                )
                zones.append(cur)
            elif cur is not None and f[0] == "P":
                b = tuple(map(float, f[1].split(",")))
                outer = [tuple(map(float, p.split(","))) for p in f[2].split(";")]  # type: ignore[misc]
                cur.polygons.append(build_lez.RingPolygon(b[0], b[1], b[2], b[3], outer, []))
            elif cur is not None and f[0] == "H" and cur.polygons:
                cur.polygons[-1].holes.append([tuple(map(float, p.split(","))) for p in f[1].split(";")])  # type: ignore[misc]
        build_lez.validate_built_zones(zones)

    def test_french_phase_transition_builds_and_cuts_all_emitted_phases_for_2026_and_2027(self) -> None:
        import contextlib
        import gzip
        import io
        import json
        import tempfile

        ring_bx = [[[-0.70, 44.80], [-0.55, 44.80], [-0.55, 44.90], [-0.70, 44.90], [-0.70, 44.80]]]
        ring_se = [[[4.35, 45.40], [4.45, 45.40], [4.45, 45.48], [4.35, 45.48], [4.35, 45.40]]]
        ring_filler = [[[1.40, 43.55], [1.50, 43.55], [1.50, 43.65], [1.40, 43.65], [1.40, 43.55]]]
        aires = {
            "features": [
                {
                    "properties": {
                        "id": "243300316-ZFE-001",
                        "vp_critair": "NC",
                        "vul_critair": "NC",
                        "pl_critair": "NC",
                        "vp_horaires": "Mo-Su : 00:00-00:00",
                        "date_debut": "2025-01-01",
                        "date_fin": "2999-12-31",
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring_bx},
                },
                {
                    "properties": {
                        "id": "244200770-ZFE-002",
                        "vp_critair": "",
                        "vul_critair": "V4",
                        "pl_critair": "V4",
                        "vp_horaires": "Mo-Su : 00:00-00:00",
                        "date_debut": "2025-01-01",
                        "date_fin": "2026-12-31",
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring_se},
                },
                {
                    "properties": {
                        "id": "244200770-ZFE-003",
                        "vp_critair": "",
                        "vul_critair": "V3",
                        "pl_critair": "V3",
                        "vp_horaires": "Mo-Su : 00:00-00:00",
                        "date_debut": "2027-01-01",
                        "date_fin": "2999-12-31",
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring_se},
                },
                {
                    "properties": {
                        "id": "243100518-ZFE-001",
                        "vp_critair": "V4",
                        "vul_critair": "V4",
                        "pl_critair": "V4",
                        "date_debut": "2023-01-01",
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring_filler},
                },
                {
                    "properties": {
                        "id": "200046977-ZFE-001",
                        "vp_critair": "V3",
                        "vul_critair": "V3",
                        "pl_critair": "V3",
                        "date_debut": "2024-01-01",
                    },
                    "geometry": {"type": "Polygon", "coordinates": ring_filler},
                },
            ]
        }
        zfe_csv = (
            "siren;code;epci_principal\n"
            "243300316;BDX;Bordeaux Métropole\n"
            "244200770;STE;Saint-Étienne Métropole\n"
            "243100518;TLS;Toulouse Métropole\n"
            "200046977;LYO;Métropole de Lyon\n"
        )
        ndw_regs = [
            """<cz:urbanVehicleAccessRegulation id="NDW11_amsterdam">
              <cz:name><com:values><com:value lang="nl">Milieuzone Amsterdam</com:value></com:values></cz:name>
              <cz:status>active</cz:status>
              <cz:urlForFurtherInformation>https://www.amsterdam.nl/</cz:urlForFurtherInformation>
              <cz:trafficRegulationOrder id="TRO_1">
                <tro:trafficRegulation id="TR_1">
                  <tro:condition xsi:type="tro:ConditionSet" id="CS_1">
                    <tro:conditions xsi:type="tro:LocationCondition" id="AREA_1">
                      <tro:locationByOrder xsi:type="loc:AreaLocation">
                        <loc:gmlPolygon><loc:exterior><loc:posList>52.32 4.80 52.32 4.98 52.42 4.98 52.42 4.80 52.32 4.80</loc:posList></loc:exterior></loc:gmlPolygon>
                      </tro:locationByOrder>
                    </tro:conditions>
                    <tro:conditions xsi:type="tro:VehicleCondition" id="restriction_VC_1">
                      <tro:vehicleCharacteristics>
                        <com:fuelType>diesel</com:fuelType>
                        <com:_vehicleCharacteristicsExtension><com:vehicleCharacteristicsExtended><comx:regulatedCharacteristics><comx:euVehicleCategory>m1</comx:euVehicleCategory></comx:regulatedCharacteristics></com:vehicleCharacteristicsExtended></com:_vehicleCharacteristicsExtension>
                      </tro:vehicleCharacteristics>
                    </tro:conditions>
                    <tro:conditions xsi:type="tro:ConditionSet" id="1_VCECVAC_CS_1">
                      <tro:conditions xsi:type="tro:VehicleCondition" id="VC_1">
                        <tro:vehicleCharacteristics><com:_vehicleCharacteristicsExtension><com:vehicleCharacteristicsExtended><comx:regulatedCharacteristics><comx:euVehicleCategory>m1</comx:euVehicleCategory></comx:regulatedCharacteristics></com:vehicleCharacteristicsExtended></com:_vehicleCharacteristicsExtension></tro:vehicleCharacteristics>
                      </tro:conditions>
                      <tro:conditions xsi:type="tro:VehicleCondition" id="EC_1">
                        <tro:vehicleCharacteristics><com:emissions><com:emissionClassificationEuro>euro5</com:emissionClassificationEuro></com:emissions></tro:vehicleCharacteristics>
                      </tro:conditions>
                      <tro:conditions xsi:type="tro:ValidityCondition" id="VAL_1">
                        <tro:validityByOrder><com:validityTimeSpecification><com:overallStartTime>2025-01-01T00:00:00</com:overallStartTime><com:overallEndTime>2028-12-31T23:59:59</com:overallEndTime></com:validityTimeSpecification></tro:validityByOrder>
                      </tro:conditions>
                    </tro:conditions>
                  </tro:condition>
                </tro:trafficRegulation>
              </cz:trafficRegulationOrder>
            </cz:urbanVehicleAccessRegulation>"""
        ] + [
            f'<cz:urbanVehicleAccessRegulation id="NDW11_inactive_{i}"><cz:status>inactive</cz:status></cz:urbanVehicleAccessRegulation>'
            for i in range(19)
        ]
        ndw_xml = (
            '<?xml version="1.0" encoding="UTF-8"?>'
            '<mc:messageContainer xmlns:mc="http://datex2.eu/schema/3/messageContainer" '
            'xmlns:cz="http://datex2.eu/schema/3/controlledZone" '
            'xmlns:com="http://datex2.eu/schema/3/common" '
            'xmlns:tro="http://datex2.eu/schema/3/trafficRegulation" '
            'xmlns:loc="http://datex2.eu/schema/3/locationReferencing" '
            'xmlns:comx="http://datex2.eu/schema/3/commonExtension" '
            'xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">'
            + "".join(ndw_regs)
            + "</mc:messageContainer>"
        ).encode("utf-8")

        def _osm_rel(rid: int, name: str, w: float, s: float, e: float, n: float, extra_tags: dict | None = None) -> dict:
            tags = {"boundary": "low_emission_zone", "name": name}
            if extra_tags:
                tags.update(extra_tags)
            return {
                "type": "relation",
                "id": rid,
                "tags": tags,
                "members": [{"type": "way", "ref": rid * 10, "role": "outer", "geometry": _box_ring(w, s, e, n)}],
            }

        overpass = {
            "elements": [
                _osm_rel(14980, "Berlin Environmental Zone", 13.26, 52.46, 13.48, 52.56, {"access": "green_sticker_germany"}),
                _osm_rel(9979634, "ZFE Grand Paris", 2.20, 48.80, 2.45, 48.95, {"motor_vehicle:conditional": "no @ (emissions<=euro_4)"}),
                _osm_rel(3937563, "London Low Emission Zone", -0.55, 51.40, 0.10, 51.60),
                _osm_rel(4016166, "Umweltzone München", 11.50, 48.10, 11.65, 48.20),
                _osm_rel(271888, "Umweltzone Stuttgart", 9.10, 48.72, 9.26, 48.84),
                _osm_rel(7538499, "Umweltzone Frankfurt", 8.60, 50.08, 8.74, 50.16),
                _osm_rel(7966939, "Bruxelles LEZ", 4.30, 50.80, 4.42, 50.90),
                _osm_rel(7966961, "Antwerpen LEZ", 4.36, 51.18, 4.46, 51.25),
            ]
            + [_osm_rel(900000 + i, f"Filler Zone {i}", 10.0, 50.0, 10.1, 50.1) for i in range(95)]
        }
        darmstadt = {
            "elements": [
                {
                    "type": "way",
                    "id": 1,
                    "tags": {"name": "Heinrichstraße", "motorcar:conditional": "no @ (emissions<=euro_5)"},
                    "geometry": [{"lon": 8.65, "lat": 49.87}, {"lon": 8.66, "lat": 49.87}],
                }
            ]
        }
        stuttgart_inner = {
            "elements": [
                {
                    "type": "relation",
                    "id": 1107850,
                    "members": [
                        {"type": "way", "ref": 1, "role": "outer", "geometry": _box_ring(9.10, 48.74, 9.25, 48.82)},
                    ],
                }
            ]
            + [{"type": "relation", "id": 1107900 + i, "members": []} for i in range(7)]
        }
        es_ring = [[[-3.75, 40.38], [-3.65, 40.38], [-3.65, 40.46], [-3.75, 40.46], [-3.75, 40.38]]]
        es_atlas = {
            "zonas": [
                {
                    "id": "28079-madrid",
                    "nombre": "Madrid ZBE",
                    "estado": "activa",
                    "estadoSancion": "solo_episodios",
                    "geometria": {"type": "Polygon", "coordinates": es_ring},
                    "reglas": [],
                },
                {
                    "id": "08019-barcelona",
                    "nombre": "Barcelona ZBE",
                    "estado": "activa",
                    "estadoSancion": "solo_episodios",
                    "geometria": {"type": "Polygon", "coordinates": es_ring},
                    "reglas": [],
                },
            ]
            + [
                {
                    "id": f"99999-filler-{i}",
                    "nombre": f"ZBE Filler {i}",
                    "estado": "activa",
                    "estadoSancion": "solo_episodios",
                    "geometria": {"type": "Polygon", "coordinates": es_ring},
                    "reglas": [],
                }
                for i in range(18)
            ]
        }
        uk_ulez = {
            "type": "FeatureCollection",
            "crs": {"type": "name", "properties": {"name": "urn:ogc:def:crs:EPSG::27700"}},
            "features": [
                {
                    "type": "Feature",
                    "properties": {"BOUNDARY": "Low Emission Zone"},
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[498000, 165000], [550000, 165000], [550000, 195000], [498000, 195000], [498000, 165000]]],
                    },
                }
            ],
        }

        with tempfile.TemporaryDirectory() as td:
            root = pathlib.Path(td)
            uba_p = root / "uba.html"
            fr_aires_p = root / "aires.geojson"
            fr_ids_p = root / "zfe_ids.csv"
            ndw_p = root / "ndw.xml.gz"
            op_p = root / "overpass.json"
            da_p = root / "darmstadt.json"
            st_p = root / "stuttgart-inner.json"
            es_p = root / "es-atlas.json"
            uk_p = root / "uk-ulez.json"
            uba_p.write_text(_sample_uba_html(), "utf-8")
            fr_aires_p.write_text(json.dumps(aires), "utf-8")
            fr_ids_p.write_text(zfe_csv, "utf-8")
            ndw_p.write_bytes(gzip.compress(ndw_xml))
            op_p.write_text(json.dumps(overpass), "utf-8")
            da_p.write_text(json.dumps(darmstadt), "utf-8")
            st_p.write_text(json.dumps(stuttgart_inner), "utf-8")
            es_p.write_text(json.dumps(es_atlas), "utf-8")
            uk_p.write_text(json.dumps(uk_ulez), "utf-8")

            def _run_date(date_str: str) -> dict[str, list[build_lez.RingPolygon]]:
                out_p = root / f"lez-{date_str}.tsv.gz"
                with contextlib.redirect_stdout(io.StringIO()):
                    rc = build_lez.main(
                        [
                            "--date",
                            date_str,
                            "--uba",
                            str(uba_p),
                            "--fr-aires",
                            str(fr_aires_p),
                            "--fr-ids",
                            str(fr_ids_p),
                            "--ndw",
                            str(ndw_p),
                            "--overpass",
                            str(op_p),
                            "--darmstadt",
                            str(da_p),
                            "--stuttgart-inner",
                            str(st_p),
                            "--es-atlas",
                            str(es_p),
                            "--uk-ulez",
                            str(uk_p),
                            "--reference-lez",
                            "none",
                            "--out",
                            str(out_p),
                        ]
                    )
                self.assertEqual(0, rc)
                parsed: dict[str, list[build_lez.RingPolygon]] = {}
                cur_id: str | None = None
                for line in gzip.open(out_p, "rt", encoding="utf-8"):
                    f = line.rstrip("\n").split("\t")
                    if f[0] == "Z":
                        cur_id = f[1]
                        parsed[cur_id] = []
                    elif cur_id is not None and f[0] == "P":
                        b = tuple(map(float, f[1].split(",")))
                        outer = [tuple(map(float, p.split(","))) for p in f[2].split(";")]  # type: ignore[misc]
                        parsed[cur_id].append(build_lez.RingPolygon(b[0], b[1], b[2], b[3], outer, []))
                    elif cur_id is not None and f[0] == "H" and parsed[cur_id]:
                        parsed[cur_id][-1].holes.append([tuple(map(float, p.split(","))) for p in f[1].split(";")])  # type: ignore[misc]
                return parsed

            zones_2026 = _run_date("2026-12-31")
            self.assertIn("fr:244200770-ZFE-002", zones_2026)
            self.assertIn("fr:244200770-ZFE-003", zones_2026)
            self.assertIn("fr:243300316-ZFE-001", zones_2026)
            for zid in ("fr:244200770-ZFE-002", "fr:244200770-ZFE-003"):
                rec = build_lez.ZoneRecord(
                    zone_id=zid, country="FR", name="", kind="lez", flags=set(),
                    diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None,
                    sticker="", weight_min_tonnes=None, charge="", hours="",
                    valid_from="", valid_to="", source="", checked_date="", url="", rule_note="",
                    polygons=zones_2026[zid],
                )
                self.assertFalse(build_lez._zone_contains(rec, 4.412355, 45.455285))
                self.assertTrue(build_lez._zone_contains(rec, 4.3872, 45.4397))

            zones_2027 = _run_date("2027-01-02")
            self.assertNotIn("fr:244200770-ZFE-002", zones_2027)
            self.assertIn("fr:244200770-ZFE-003", zones_2027)
            rec_003 = build_lez.ZoneRecord(
                zone_id="fr:244200770-ZFE-003", country="FR", name="", kind="lez", flags=set(),
                diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None,
                sticker="", weight_min_tonnes=None, charge="", hours="",
                valid_from="", valid_to="", source="", checked_date="", url="", rule_note="",
                polygons=zones_2027["fr:244200770-ZFE-003"],
            )
            self.assertFalse(build_lez._zone_contains(rec_003, 4.412355, 45.455285))
            self.assertTrue(build_lez._zone_contains(rec_003, 4.3872, 45.4397))

            # Uncut second phase under the same French prefix must still fail validation.
            uncut_003 = build_lez.ZoneRecord(
                zone_id="fr:244200770-ZFE-003", country="FR", name="Saint-Étienne Métropole", kind="lez", flags=set(),
                diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None,
                sticker="crit_air:vp=-,vul=2,pl=2", weight_min_tonnes=None, charge="", hours="24/7",
                valid_from="2027-01-01", valid_to="", source="transport.data.gouv.fr",
                checked_date="2026-12-31", url="", rule_note="",
                polygons=build_lez._geojson_geom_to_polygons({"type": "Polygon", "coordinates": ring_se}),
            )
            bad_zones_2026 = [
                build_lez.ZoneRecord(
                    zone_id=zid, country="FR", name="", kind="lez", flags=set(),
                    diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None,
                    sticker="", weight_min_tonnes=None, charge="", hours="",
                    valid_from="", valid_to="", source="", checked_date="", url="", rule_note="",
                    polygons=polys,
                )
                for zid, polys in zones_2026.items()
                if zid != "fr:244200770-ZFE-003"
            ] + [uncut_003]
            with self.assertRaisesRegex(RuntimeError, "fr:244200770-ZFE-003"):
                build_lez.validate_built_zones(bad_zones_2026)

            # Missing every phase of a French cut prefix must fail validation.
            without_se = [z for z in bad_zones_2026 if not z.zone_id.startswith("fr:244200770-")]
            with self.assertRaisesRegex(RuntimeError, "fr:244200770-"):
                build_lez.validate_built_zones(without_se)

    def test_write_cuts_generates_parseable_table_from_road_selector(self) -> None:
        import json
        import tempfile

        def _z(zid: str, w: float, s: float, e: float, n: float) -> build_lez.ZoneRecord:
            return build_lez.ZoneRecord(
                zone_id=zid, country="XX", name=zid, kind="lez", flags=set(),
                diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None,
                sticker="", weight_min_tonnes=None, charge="", hours="24/7",
                valid_from="", valid_to="", source="Test", checked_date="2026-12-31",
                url="https://example.org/", rule_note="",
                polygons=build_lez._geojson_geom_to_polygons(
                    {"type": "Polygon", "coordinates": [[[w, s], [e, s], [e, n], [w, n], [w, s]]]}
                ),
            )

        zones = [
            _z("osm:r14980", 13.26, 52.46, 13.48, 52.56),
            _z("fr:243300316-ZFE-001", -0.70, 44.80, -0.55, 44.90),
            _z("fr:244200770-ZFE-003", 4.35, 45.40, 4.45, 45.48),
            _z("osm:r9979634", 2.20, 48.80, 2.45, 48.95),
            _z("osm:r3937563", -0.55, 51.40, 0.10, 51.60),
            _z("gb:london-ulez", -0.55, 51.40, 0.10, 51.60),
        ]
        motorways = {
            "elements": [
                {"type": "way", "id": 1, "tags": {"highway": "motorway", "ref": "A 100"}, "geometry": [{"lon": 13.2848, "lat": 52.509}, {"lon": 13.2848, "lat": 52.511}]},
                {"type": "way", "id": 2, "tags": {"highway": "motorway", "ref": "A 100"}, "geometry": [{"lon": 13.3092, "lat": 52.481}, {"lon": 13.3092, "lat": 52.484}]},
                {"type": "way", "id": 3, "tags": {"highway": "motorway", "ref": "A 630"}, "geometry": [{"lon": -0.662115, "lat": 44.855}, {"lon": -0.662115, "lat": 44.858}]},
                {"type": "way", "id": 4, "tags": {"highway": "trunk", "ref": "N 88"}, "geometry": [{"lon": 4.412355, "lat": 45.454}, {"lon": 4.412355, "lat": 45.457}]},
                {"type": "way", "id": 5, "tags": {"highway": "motorway", "ref": "A 86"}, "geometry": [{"lon": 2.35587, "lat": 48.921}, {"lon": 2.35587, "lat": 48.924}]},
                {"type": "way", "id": 6, "tags": {"highway": "motorway", "ref": "M25"}, "geometry": [{"lon": -0.495215, "lat": 51.473}, {"lon": -0.495215, "lat": 51.476}]},
                {"type": "way", "id": 7, "tags": {"highway": "motorway", "ref": "M25"}, "geometry": [{"lon": -0.49607, "lat": 51.487}, {"lon": -0.49607, "lat": 51.490}]},
            ]
        }
        tsv = build_lez.serialize_excluded_cuts_tsv(zones, motorways, "2026-12-31")
        parsed = build_lez.parse_excluded_cuts_tsv(tsv)
        build_lez.apply_excluded_motorways(zones, parsed)
        build_lez.validate_built_zones(zones)
        with tempfile.TemporaryDirectory() as td:
            with self.assertRaisesRegex(RuntimeError, "--motorways"):
                build_lez.main(["--reference-lez", "none", "--write-cuts", str(pathlib.Path(td) / "out.tsv")])

    def test_london_ulez_excludes_m25_and_keeps_m4_and_unproven_zones_uncut(self) -> None:
        ulez_rule = build_lez.excluded_motorways_rule_for("gb:london-ulez")
        self.assertIsNotNone(ulez_rule)
        assert ulez_rule is not None
        self.assertTrue(ulez_rule.matches_ref("M25"))
        self.assertFalse(ulez_rule.matches_ref("M11"))
        self.assertFalse(ulez_rule.matches_ref("M4"))
        self.assertIsNone(build_lez.excluded_motorways_rule_for("es:28079-madrid-madrid-zbe"))
        self.assertIsNone(build_lez.excluded_motorways_rule_for("es:18087-granada"))

        ulez = {
            "type": "FeatureCollection",
            "crs": {"type": "name", "properties": {"name": "urn:ogc:def:crs:EPSG::27700"}},
            "features": [
                {
                    "type": "Feature",
                    "properties": {"BOUNDARY": "Low Emission Zone"},
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[501000, 165000], [550000, 165000], [550000, 195000], [501000, 195000], [501000, 165000]]],
                    },
                }
            ],
        }
        zone = build_lez.parse_uk_ulez(ulez, "2026-12-31")
        motorways = {
            "elements": [
                {
                    "type": "way",
                    "id": 4001,
                    "tags": {"highway": "motorway", "ref": "M25"},
                    "geometry": [{"lon": -0.50, "lat": 51.45}, {"lon": -0.50, "lat": 51.55}],
                },
                {
                    "type": "way",
                    "id": 4002,
                    "tags": {"highway": "motorway", "ref": "M4"},
                    "geometry": [{"lon": -0.50, "lat": 51.50}, {"lon": -0.40, "lat": 51.50}],
                },
            ]
        }
        build_lez.apply_excluded_motorways_from_network([zone], motorways)

        def inside(lon: float, lat: float) -> bool:
            return any(
                build_lez.point_in_ring(lon, lat, p.outer)
                and not any(build_lez.point_in_ring(lon, lat, h) for h in p.holes)
                for p in zone.polygons
            )

        self.assertFalse(inside(-0.50, 51.48))
        self.assertTrue(inside(-0.42, 51.50))

    def test_es_atlas_rules_phases_schedules_and_osm_dedup(self) -> None:
        ring = [[[-3.75, 40.38], [-3.65, 40.38], [-3.65, 40.45], [-3.75, 40.45], [-3.75, 40.38]]]
        atlas = {
            "zonas": [
                {
                    "id": "28079-madrid",
                    "nombre": "Madrid ZBE",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "urlOficial": "https://madrid.es/go/zbe",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [
                        {
                            "acceso": "prohibido",
                            "etiquetas": ["A"],
                            "condicion": "siempre",
                            "desde": "2025-01-01",
                            "hasta": None,
                            "horario": {"dias": "L-D", "tramos": [{"desde": "00:00", "hasta": "24:00"}], "festivos": True},
                        }
                    ],
                },
                {
                    "id": "48020-bilbao",
                    "nombre": "ZBE Bilbao",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": [[[-2.96, 43.25], [-2.91, 43.25], [-2.91, 43.28], [-2.96, 43.28], [-2.96, 43.25]]]},
                    "reglas": [
                        {
                            "acceso": "prohibido",
                            "etiquetas": ["A"],
                            "condicion": "siempre",
                            "desde": "2025-06-15",
                            "hasta": None,
                            "horario": {"dias": "L-V", "tramos": [{"desde": "07:00", "hasta": "20:00"}], "festivos": False},
                        },
                        {
                            "acceso": "solo_aparcamiento",
                            "etiquetas": ["B"],
                            "condicion": "siempre",
                            "desde": "2025-06-15",
                            "hasta": "2029-12-31",
                            "horario": {"dias": "L-V", "tramos": [{"desde": "07:00", "hasta": "20:00"}], "festivos": False},
                        },
                        {
                            "acceso": "prohibido",
                            "etiquetas": ["B"],
                            "condicion": "siempre",
                            "desde": "2030-01-01",
                            "hasta": None,
                            "horario": {"dias": "L-V", "tramos": [{"desde": "07:00", "hasta": "20:00"}], "festivos": False},
                        },
                    ],
                },
                {
                    "id": "14021-cordoba",
                    "nombre": "ZBE Córdoba",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": [[[-4.80, 37.87], [-4.76, 37.87], [-4.76, 37.90], [-4.80, 37.90], [-4.80, 37.87]]]},
                    "reglas": [{"acceso": "prohibido", "etiquetas": ["C", "B", "A"], "condicion": "siempre"}],
                },
                {
                    "id": "29067-malaga",
                    "nombre": "Malaga ZBE",
                    "estado": "suspendida",
                    "estadoSancion": "suspendida",
                    "geometria": {"type": "Polygon", "coordinates": [[[-4.44, 36.70], [-4.40, 36.70], [-4.40, 36.74], [-4.44, 36.74], [-4.44, 36.70]]]},
                    "reglas": [],
                },
            ] + [
                {
                    "id": f"99999-filler-{i}",
                    "nombre": f"ZBE Filler {i}",
                    "estado": "activa",
                    "estadoSancion": "solo_episodios",
                    "geometria": {"type": "Polygon", "coordinates": [[[float(i), 40.0], [float(i) + 0.1, 40.0], [float(i) + 0.1, 40.1], [float(i), 40.1], [float(i), 40.0]]]},
                    "reglas": [{"acceso": "prohibido", "condicion": "episodio_contaminacion", "desde": "2025-12-31", "hasta": None}],
                }
                for i in range(18)
            ]
        }
        es_zones, boxes = build_lez.parse_es_atlas(atlas, "2026-12-31")
        by_id = {z.zone_id: z for z in es_zones}
        self.assertIn("es:28079-madrid", by_id)
        self.assertEqual(4, by_id["es:28079-madrid"].diesel_min_euro)
        self.assertEqual(3, by_id["es:28079-madrid"].petrol_min_euro)
        self.assertEqual("24/7", by_id["es:28079-madrid"].hours)
        # Suspended Malaga is skipped and its shape never replaces an OSM zone: only the 21 zones in force are shapes
        self.assertNotIn("es:29067-malaga", by_id)
        self.assertEqual(21, len(boxes))
        # Bilbao phases split cleanly: A banned + B garage parking in 2026, B banned in 2030
        self.assertEqual(4, by_id["es:48020-bilbao#1"].diesel_min_euro)
        self.assertEqual("2029-12-31", by_id["es:48020-bilbao#1"].valid_to)
        self.assertEqual("Mo-Fr 07:00-20:00; PH off", by_id["es:48020-bilbao#1"].hours)
        self.assertIn("es:48020-bilbao-park", by_id)
        self.assertIn("permit_non_compliant", by_id["es:48020-bilbao-park"].flags)
        self.assertEqual(6, by_id["es:48020-bilbao-park"].diesel_min_euro)
        self.assertEqual(6, by_id["es:48020-bilbao#2"].diesel_min_euro)
        self.assertEqual("2030-01-01", by_id["es:48020-bilbao#2"].valid_from)
        # ECO-or-0 keeps Check instead of false Euro 6 petrol allow
        self.assertIn("unknown", by_id["es:14021-cordoba"].flags)
        self.assertIn("ECO or 0", by_id["es:14021-cordoba"].rule_note)
        # Lisbon classified PT, not ES
        self.assertEqual("PT", build_lez._infer_country(38.72, -9.14, {"name": "Zona 1"}))
        self.assertEqual("ES", build_lez._infer_country(28.13, -15.44, {"name": "Alcarabaneras"}))

    def test_es_atlas_warning_phase_never_bans_also_when_a_phase_says_check(self) -> None:
        # Cadiz (estadoSancion `aviso`): a C phase, then an ECO phase that gives `unknown`. Both carry
        # the warning phase, so the app never reads a set DGT label as a ban there; a fining zone
        # with the same ECO rule keeps `unknown` alone.
        def zone(zid: str, sancion: str, reglas: list[dict], x: float) -> dict:
            box = [[[x, 36.5], [x + 0.05, 36.5], [x + 0.05, 36.55], [x, 36.55], [x, 36.5]]]
            return {
                "id": zid,
                "nombre": f"ZBE {zid}",
                "estado": "activa",
                "estadoSancion": sancion,
                "geometria": {"type": "Polygon", "coordinates": box},
                "reglas": reglas,
            }

        cadiz_rules = [
            {"acceso": "prohibido", "etiquetas": ["B", "A"], "condicion": "siempre", "desde": "2026-05-27"},
            {"acceso": "prohibido", "etiquetas": ["C", "B", "A"], "condicion": "siempre", "desde": "2027-05-27"},
        ]
        authorized_only = [{"acceso": "solo_autorizados", "condicion": "siempre", "desde": "2026-01-04"}]
        eco_rule = [{"acceso": "prohibido", "etiquetas": ["C", "B", "A"], "condicion": "siempre", "desde": "2023-02-18"}]
        filler = [
            zone(f"99999-filler-{i}", "solo_episodios", [{"acceso": "prohibido", "condicion": "episodio_contaminacion"}], float(i))
            for i in range(18)
        ]
        atlas = {
            "zonas": [
                zone("11012-cadiz", "aviso", cadiz_rules, -6.3),
                zone("11020-jerez", "aviso", authorized_only, -6.2),
                zone("14021-cordoba", "sanciona", eco_rule, -4.8),
            ]
            + filler
        }
        by_id = {z.zone_id: z for z in build_lez.parse_es_atlas(atlas, "2026-12-31")[0]}
        c_phase, eco_phase = by_id["es:11012-cadiz#1"], by_id["es:11012-cadiz#2"]
        self.assertEqual(("es_dgt:C", {"permit_non_compliant"}), (c_phase.sticker, c_phase.flags))
        self.assertEqual(("es_dgt:ECO", {"permit_non_compliant", "unknown"}), (eco_phase.sticker, eco_phase.flags))
        self.assertEqual("2027-05-27", eco_phase.valid_from)
        self.assertEqual("DGT ECO or 0 label required (warning phase)", eco_phase.rule_note)
        self.assertEqual({"permit_non_compliant", "unknown"}, by_id["es:11020-jerez"].flags)
        self.assertTrue(by_id["es:11020-jerez"].rule_note.endswith("(warning phase)"))
        self.assertEqual({"unknown"}, by_id["es:14021-cordoba"].flags)
        self.assertNotIn("warning phase", by_id["es:14021-cordoba"].rule_note)

    def test_es_atlas_hasta_cutpoints_gaps_and_weight_scopes(self) -> None:
        ring = [[[-3.75, 40.38], [-3.65, 40.38], [-3.65, 40.45], [-3.75, 40.45], [-3.75, 40.38]]]
        atlas = {
            "zonas": [
                {
                    "id": "99001-gap-and-weight",
                    "nombre": "ZBE Gap Weight",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [
                        {
                            "acceso": "prohibido",
                            "etiquetas": ["A"],
                            "condicion": "siempre",
                            "desde": "2026-01-01",
                            "hasta": "2026-12-31",
                        },
                        {
                            "acceso": "prohibido",
                            "etiquetas": ["B", "A"],
                            "condicion": "siempre",
                            "desde": "2027-06-01",
                            "hasta": None,
                        },
                        {
                            "acceso": "prohibido",
                            "etiquetas": ["C", "B", "A"],
                            "vehiculos": {"mmaMinimaKg": 12000},
                            "condicion": "siempre",
                            "desde": "2026-01-01",
                            "hasta": None,
                        },
                    ],
                },
            ]
            + [
                {
                    "id": f"99999-filler-{i}",
                    "nombre": f"ZBE Filler {i}",
                    "estado": "activa",
                    "estadoSancion": "solo_episodios",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [],
                }
                for i in range(19)
            ]
        }
        es_zones, _ = build_lez.parse_es_atlas(atlas, "2026-12-31")
        by_id = {z.zone_id: z for z in es_zones}
        # Unweighted car rules stay separate from >= 12 t truck rules, and gap 2027-01-01..2027-05-31 is not bridged
        self.assertEqual("2026-12-31", by_id["es:99001-gap-and-weight-s1#1"].valid_to)
        self.assertEqual("2027-06-01", by_id["es:99001-gap-and-weight-s1#2"].valid_from)
        self.assertIsNone(by_id["es:99001-gap-and-weight-s1#1"].weight_min_tonnes)
        self.assertEqual(12.0, by_id["es:99001-gap-and-weight-s2"].weight_min_tonnes)
        # Atlas's minimum counts itself (Manlleu: "vehículos de 12 toneladas o más")
        self.assertIn("weight_min_inclusive", by_id["es:99001-gap-and-weight-s2"].flags)
        self.assertTrue(by_id["es:99001-gap-and-weight-s2"].rule_note.startswith("12 t or more: "))
        self.assertNotIn("weight_min_inclusive", by_id["es:99001-gap-and-weight-s1#1"].flags)

    def test_es_atlas_last_calendar_day_as_hasta_is_an_open_end(self) -> None:
        ring = [[[-0.40, 39.45], [-0.35, 39.45], [-0.35, 39.50], [-0.40, 39.50], [-0.40, 39.45]]]
        atlas = self._atlas_with(
            [
                {
                    "id": "99005-open-end",
                    "nombre": "ZBE Open End",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [
                        {"acceso": "prohibido", "etiquetas": ["A"], "condicion": "siempre", "desde": "2026-01-01", "hasta": "9999-12-31"},
                    ],
                },
                {
                    "id": "99006-open-end-then-stricter",
                    "nombre": "ZBE Open End Stricter",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [
                        {"acceso": "prohibido", "etiquetas": ["A"], "condicion": "siempre", "desde": "2026-01-01", "hasta": "9999-12-31"},
                        {"acceso": "prohibido", "etiquetas": ["B", "A"], "condicion": "siempre", "desde": "2027-06-01", "hasta": "9999-12-31T00:00:00"},
                    ],
                },
            ]
        )
        # 9999-12-31 has no next day: it reads as "no end", never as a phase ending that day
        es_zones, _ = build_lez.parse_es_atlas(atlas, "2026-12-31")
        by_id = {z.zone_id: z for z in es_zones}
        open_end = by_id["es:99005-open-end"]
        self.assertEqual("", open_end.valid_to)
        self.assertEqual(4, open_end.diesel_min_euro)
        first = by_id["es:99006-open-end-then-stricter#1"]
        second = by_id["es:99006-open-end-then-stricter#2"]
        self.assertEqual("2027-05-31", first.valid_to)
        self.assertEqual(4, first.diesel_min_euro)
        self.assertEqual("2027-06-01", second.valid_from)
        self.assertEqual("", second.valid_to)
        self.assertEqual(6, second.diesel_min_euro)
        self.assertNotIn("es:99006-open-end-then-stricter#3", by_id)

    def _atlas_with(self, zonas: list[dict]) -> dict:
        ring = [[[5.0, 40.0], [5.1, 40.0], [5.1, 40.1], [5.0, 40.1], [5.0, 40.0]]]
        return {
            "zonas": zonas
            + [
                {
                    "id": f"99999-filler-{i}",
                    "nombre": f"ZBE Filler {i}",
                    "estado": "programada",
                    "estadoSancion": "aprobada_sin_aplicar",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [],
                }
                for i in range(20)
            ]
        }

    def test_es_atlas_dgt_zero_is_a_label_rule_and_mixed_hours_say_check(self) -> None:
        ring = [[[2.70, 39.76], [2.72, 39.76], [2.72, 39.78], [2.70, 39.78], [2.70, 39.76]]]
        weekday = {"dias": "L-V", "tramos": [{"desde": "07:00", "hasta": "20:00"}], "festivos": True}
        always = {"dias": "L-D", "tramos": [{"desde": "00:00", "hasta": "24:00"}], "festivos": True}
        atlas = self._atlas_with(
            [
                {
                    "id": "07061-zbe-soller",
                    "nombre": "ZBE Sóller",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [{"acceso": "prohibido", "etiquetas": ["ECO", "C", "B", "A"], "condicion": "siempre", "horario": always}],
                },
                {
                    "id": "99002-mixed",
                    "nombre": "ZBE Mixed",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [
                        {"acceso": "prohibido", "etiquetas": ["A"], "condicion": "siempre", "horario": weekday},
                        {"acceso": "prohibido", "etiquetas": ["B", "A"], "condicion": "siempre", "horario": always},
                    ],
                },
                {
                    "id": "99003-same-hours",
                    "nombre": "ZBE Same",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [
                        {"acceso": "prohibido", "etiquetas": ["A"], "condicion": "siempre", "horario": weekday},
                        {"acceso": "prohibido", "etiquetas": ["B", "A"], "condicion": "siempre", "horario": weekday},
                    ],
                },
                {
                    "id": "99004-ban-without-hours",
                    "nombre": "ZBE Ban Park",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [
                        {"acceso": "prohibido", "etiquetas": ["A"], "condicion": "siempre"},
                        {"acceso": "solo_aparcamiento", "etiquetas": ["B"], "condicion": "siempre", "horario": weekday},
                    ],
                },
            ]
        )
        es_zones, _ = build_lez.parse_es_atlas(atlas, "2026-12-31")
        by_id = {z.zone_id: z for z in es_zones}
        # The ban has no schedule of its own: it never takes the parking rule's weekday hours
        self.assertEqual("", by_id["es:99004-ban-without-hours"].hours)
        self.assertEqual("Mo-Fr 07:00-20:00", by_id["es:99004-ban-without-hours-park"].hours)
        soller = by_id["es:07061-zbe-soller"]
        self.assertNotIn("zero_emission", soller.flags)
        self.assertNotIn("unknown", soller.flags)
        self.assertEqual("es_dgt:0", soller.sticker)
        self.assertEqual("DGT 0 label required", soller.rule_note)
        mixed = by_id["es:99002-mixed"]
        self.assertIn("unknown", mixed.flags)
        self.assertEqual("", mixed.hours)
        self.assertIsNone(mixed.diesel_min_euro)
        same = by_id["es:99003-same-hours"]
        self.assertEqual(6, same.diesel_min_euro)
        self.assertEqual("Mo-Fr 07:00-20:00", same.hours)

    def test_es_osm_zone_goes_only_when_atlas_zones_in_force_cover_the_same_place(self) -> None:
        def es_osm(zid: str, ring: list[tuple[float, float]]) -> build_lez.ZoneRecord:
            return build_lez.ZoneRecord(
                zone_id=zid, country="ES", name=f"OSM {zid}", kind="lez", flags={"unknown"},
                diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None, sticker="",
                weight_min_tonnes=None, charge="", hours="", valid_from="", valid_to="",
                source="OpenStreetMap", checked_date="2026-12-31", url="", rule_note="",
                polygons=[build_lez.build_ring_polygon(ring, [])],
            )

        def box(w: float, s: float, e: float, n: float) -> list[tuple[float, float]]:
            return [(w, s), (e, s), (e, n), (w, n), (w, s)]

        def atlas_zone(zid: str, estado: str, sancion: str, ring: list[tuple[float, float]]) -> dict:
            return {
                "id": zid,
                "nombre": f"ZBE {zid}",
                "estado": estado,
                "estadoSancion": sancion,
                "geometria": {"type": "Polygon", "coordinates": [[list(p) for p in ring]]},
                "reglas": [{"acceso": "prohibido", "etiquetas": ["A"], "condicion": "siempre"}],
            }

        atlas = self._atlas_with(
            [
                atlas_zone("same", "activa", "sanciona", box(1.0, 41.0, 1.1, 41.1)),
                atlas_zone("future", "programada", "aprobada_sin_aplicar", box(2.0, 41.0, 2.1, 41.1)),
                atlas_zone("suspended", "suspendida", "suspendida", box(3.0, 41.0, 3.1, 41.1)),
                # An L shape whose box covers the OSM square below but whose area does not.
                atlas_zone("corner", "activa", "sanciona", [(4.0, 41.0), (4.2, 41.0), (4.2, 41.02), (4.02, 41.02), (4.02, 41.2), (4.0, 41.2), (4.0, 41.0)]),
            ]
        )
        _, shapes = build_lez.parse_es_atlas(atlas, "2026-12-31")
        osm = [
            es_osm("osm:same", box(1.0, 41.0, 1.1, 41.1)),
            es_osm("osm:future", box(2.0, 41.0, 2.1, 41.1)),
            es_osm("osm:suspended", box(3.0, 41.0, 3.1, 41.1)),
            es_osm("osm:corner", box(4.05, 41.05, 4.15, 41.15)),
        ]
        anchors = ["muenchen", "stuttgart", "berlin", "frankfurt", "amsterdam", "bruxelles", "antwerpen", "paris", "london", "madrid", "barcelona"]
        filler = [
            build_lez.ZoneRecord(
                zone_id=f"xx:{i}", country="XX", name=f"{anchors[i % len(anchors)]} {i}", kind="lez", flags=set(),
                diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None, sticker="", weight_min_tonnes=None,
                charge="", hours="", valid_from="", valid_to="", source="Test", checked_date="2026-12-31", url="",
                rule_note="", polygons=[build_lez.build_ring_polygon(box(10.0, 50.0, 10.1, 50.1), [])],
            )
            for i in range(110)
        ]
        merged = build_lez.merge_official_and_osm(osm, [], [], es_zones=[], es_in_force_shapes=shapes, extra_zones=filler, reference_path=None)
        kept = {z.zone_id for z in merged if z.zone_id.startswith("osm:")}
        self.assertEqual({"osm:future", "osm:suspended", "osm:corner"}, kept)

    def test_es_atlas_shape_is_in_force_only_with_a_rule_valid_today(self) -> None:
        def atlas_zone(zid: str, lon: float, reglas: list[dict]) -> dict:
            ring = [[lon, 41.0], [lon + 0.1, 41.0], [lon + 0.1, 41.1], [lon, 41.1], [lon, 41.0]]
            return {
                "id": zid,
                "nombre": f"ZBE {zid}",
                "estado": "activa",
                "estadoSancion": "sanciona",
                "geometria": {"type": "Polygon", "coordinates": [ring]},
                "reglas": reglas,
            }

        def rule(**dates: str) -> dict:
            return {"acceso": "prohibido", "etiquetas": ["A"], "condicion": "siempre", **dates}

        atlas = self._atlas_with(
            [
                atlas_zone("future-only", 1.0, [rule(desde="2027-06-01")]),
                atlas_zone("ended-only", 2.0, [rule(hasta="2026-12-30")]),
                atlas_zone("no-rules", 3.0, []),
                atlas_zone("starts-today", 4.0, [rule(desde="2026-12-31"), rule(desde="2028-01-01")]),
                atlas_zone("ends-today", 6.0, [rule(hasta="2026-12-31")]),
            ]
        )
        _, shapes = build_lez.parse_es_atlas(atlas, "2026-12-31")
        self.assertEqual([4.0, 6.0], sorted(round(c[0].west, 3) for c in shapes))

    def test_es_covered_share_without_a_grid_point_inside_is_not_proven(self) -> None:
        def ring_polygon(ring: list[tuple[float, float]]) -> build_lez.RingPolygon:
            xs = [x for x, _ in ring]
            ys = [y for _, y in ring]
            return build_lez.RingPolygon(min(xs), min(ys), max(xs), max(ys), ring, [])

        def box(w: float, s: float, e: float, n: float) -> list[tuple[float, float]]:
            return [(w, s), (e, s), (e, n), (w, n), (w, s)]

        # A thin L along two edges of its box and two specks in opposite corners: no grid point falls
        # inside either, and an Atlas zone covers only the first corner of each.
        thin = [ring_polygon([(1.0, 41.0), (1.2, 41.0), (1.2, 41.0005), (1.0005, 41.0005), (1.0005, 41.2), (1.0, 41.2), (1.0, 41.0)])]
        two_parts = [ring_polygon(box(2.0, 41.0, 2.002, 41.002)), ring_polygon(box(2.198, 41.198, 2.2, 41.2))]
        self.assertEqual(0.0, build_lez.covered_share(thin, [[ring_polygon(box(0.99, 40.99, 1.001, 41.001))]]))
        self.assertEqual(0.0, build_lez.covered_share(two_parts, [[ring_polygon(box(1.99, 40.99, 2.01, 41.01))]]))
        # A shape the grid does sample keeps its measured share.
        square = [ring_polygon(box(3.0, 41.0, 3.1, 41.1))]
        self.assertEqual(1.0, build_lez.covered_share(square, [[ring_polygon(box(2.9, 40.9, 3.2, 41.2))]]))

    def test_uk_ulez_converts_osgb36_and_checks_london_anchor(self) -> None:
        # Big Ben ~(530268, 179706) inside box around Westminster
        ulez = {
            "type": "FeatureCollection",
            "crs": {"type": "name", "properties": {"name": "urn:ogc:def:crs:EPSG::27700"}},
            "features": [
                {
                    "type": "Feature",
                    "properties": {"BOUNDARY": "Low Emission Zone"},
                    "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[510000, 165000], [550000, 165000], [550000, 195000], [510000, 195000], [510000, 165000]]],
                    },
                }
            ],
        }
        zone = build_lez.parse_uk_ulez(ulez, "2026-12-31")
        self.assertEqual("gb:london-ulez", zone.zone_id)
        self.assertEqual(6, zone.diesel_min_euro)
        self.assertEqual(4, zone.petrol_min_euro)
        self.assertIn("charge_non_compliant", zone.flags)
        self.assertEqual("24/7; Dec 25 off", zone.hours)
        # TfL: vans and specialist vehicles over 3.5 t fall under the LEZ, not the ULEZ
        self.assertEqual(3.5, zone.weight_max_tonnes)
        row = build_lez.serialize_lez_tsv([zone], "2026-12-31").splitlines()[1].split("\t")
        self.assertEqual("3.5", row[20])
        # Fails loudly if polygon misses Trafalgar Square
        with self.assertRaises(RuntimeError):
            build_lez.parse_uk_ulez(
                {
                    "type": "FeatureCollection",
                    "crs": {"type": "name", "properties": {"name": "urn:ogc:def:crs:EPSG::27700"}},
                    "features": [
                        {
                            "type": "Feature",
                            "geometry": {"type": "Polygon", "coordinates": [[[300000, 100000], [310000, 100000], [310000, 110000], [300000, 110000], [300000, 100000]]]},
                        }
                    ],
                },
                "2026-12-31",
            )

    def test_stuttgart_inner_zone_dissolves_shared_ways_and_preserves_enclave_hole(self) -> None:
        uba = build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")
        stuttgart_json = {
            "elements": [
                {
                    "type": "relation",
                    "id": 1107850,
                    "members": [
                        {"type": "way", "ref": 1, "role": "", "geometry": [{"lon": 9.10, "lat": 48.74}, {"lon": 9.25, "lat": 48.74}, {"lon": 9.25, "lat": 48.82}]},
                        {"type": "way", "ref": 2, "role": "outer", "geometry": [{"lon": 9.25, "lat": 48.82}, {"lon": 9.10, "lat": 48.82}, {"lon": 9.10, "lat": 48.74}]},
                        {"type": "way", "ref": 9, "role": "outer", "geometry": [{"lon": 9.17, "lat": 48.75}, {"lon": 9.17, "lat": 48.81}]},
                        {"type": "way", "ref": 10, "role": "outer", "geometry": [{"lon": 9.12, "lat": 48.77}, {"lon": 9.14, "lat": 48.77}, {"lon": 9.14, "lat": 48.79}, {"lon": 9.12, "lat": 48.79}, {"lon": 9.12, "lat": 48.77}]},
                    ],
                },
                {
                    "type": "relation",
                    "id": 1107840,
                    "members": [
                        {"type": "way", "ref": 9, "role": "outer", "geometry": [{"lon": 9.17, "lat": 48.75}, {"lon": 9.17, "lat": 48.81}]},
                    ],
                },
            ]
            + [{"type": "relation", "id": 1107900 + i, "members": []} for i in range(6)]
        }
        inner = build_lez.parse_stuttgart_inner_zone(stuttgart_json, uba, "2026-12-31")
        self.assertIsNotNone(inner)
        assert inner is not None
        self.assertEqual("de:stuttgart-kleine-umweltzone", inner.zone_id)
        self.assertEqual(6, inner.diesel_min_euro)
        self.assertEqual("de_green", inner.sticker)
        self.assertEqual(1, len(inner.polygons))
        self.assertEqual(1, len(inner.polygons[0].holes))

    def test_overpass_rejects_any_non_empty_remark(self) -> None:
        self.assertEqual(
            {"elements": [{"id": 1}]},
            build_lez.validate_overpass_response({"elements": [{"id": 1}]}),
        )
        self.assertEqual(
            {"remark": "   ", "elements": [{"id": 1}]},
            build_lez.validate_overpass_response({"remark": "   ", "elements": [{"id": 1}]}),
        )
        for remark in (
            "Query stalled due to load",
            "Quota exceeded",
            "Partial result returned",
        ):
            with self.assertRaisesRegex(RuntimeError, "remark"):
                build_lez.validate_overpass_response(
                    {"remark": remark, "elements": [{"id": 1}]}
                )

    def test_es_atlas_malformed_dates_fail_loudly_naming_zone(self) -> None:
        ring = [[[2.70, 39.76], [2.72, 39.76], [2.72, 39.78], [2.70, 39.78], [2.70, 39.76]]]
        base_rule = {"acceso": "prohibido", "etiquetas": ["A"], "condicion": "siempre"}
        # Timestamp suffixes and empty/None stay valid.
        good_atlas = self._atlas_with(
            [
                {
                    "id": "99005-good-ts",
                    "nombre": "ZBE Good TS",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [
                        {**base_rule, "desde": "2025-01-01T00:00:00Z", "hasta": ""},
                    ],
                }
            ]
        )
        good_zones, _ = build_lez.parse_es_atlas(good_atlas, "2026-12-31")
        self.assertEqual("2025-01-01", next(z for z in good_zones if z.zone_id == "es:99005-good-ts").valid_from)

        # Multi-rule zone where rule 0 is valid must still validate rule 1's dates; unverified zones stay unknown.
        multi_bad = self._atlas_with(
            [
                {
                    "id": "99005-bad-date",
                    "nombre": "ZBE Bad Date",
                    "estado": "activa",
                    "estadoSancion": "sanciona",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [
                        {**base_rule, "desde": "2025-01-01"},
                        {"acceso": "prohibido", "etiquetas": ["B"], "condicion": "episodio_contaminacion", "desde": "invalid"},
                    ],
                }
            ]
        )
        with self.assertRaisesRegex(RuntimeError, "99005-bad-date"):
            build_lez.parse_es_atlas(multi_bad, "2026-12-31")

        unverified = self._atlas_with(
            [
                {
                    "id": "99006-unverified",
                    "nombre": "ZBE Unverified",
                    "estado": "sin_verificar",
                    "estadoSancion": "sin_verificar",
                    "geometria": {"type": "Polygon", "coordinates": ring},
                    "reglas": [{**base_rule, "desde": "por determinar"}],
                }
            ]
        )
        uv_zones, _ = build_lez.parse_es_atlas(unverified, "2026-12-31")
        self.assertIn("unknown", next(z for z in uv_zones if z.zone_id == "es:99006-unverified").flags)

        for field_name, bad_value, cond in (
            ("desde", "2026-02-30", "siempre"),
            ("hasta", "pending", "siempre"),
            ("desde", "2026/01/01", "siempre"),
            ("desde", "2026-01-01xyz", "siempre"),
            ("desde", "2026-01-01Tbad", "siempre"),
            ("desde", "2026-01-01 foo", "siempre"),
            ("hasta", True, "siempre"),
            ("desde", "not-a-date", "episodio_contaminacion"),
        ):
            bad_atlas = self._atlas_with(
                [
                    {
                        "id": "99005-bad-date",
                        "nombre": "ZBE Bad Date",
                        "estado": "activa",
                        "estadoSancion": "sanciona",
                        "geometria": {"type": "Polygon", "coordinates": ring},
                        "reglas": [
                            {"acceso": "prohibido", "etiquetas": ["A"], "condicion": cond, field_name: bad_value},
                        ],
                    }
                ]
            )
            with self.assertRaisesRegex(RuntimeError, "99005-bad-date"):
                build_lez.parse_es_atlas(bad_atlas, "2026-12-31")

    def test_merge_official_and_osm_rejects_partial_overpass_against_reference(self) -> None:
        import gzip
        import tempfile

        def box(w: float, s: float, e: float, n: float) -> list[tuple[float, float]]:
            return [(w, s), (e, s), (e, n), (w, n), (w, s)]

        def zrec(zid: str, country: str, name: str, lon: float = 10.0) -> build_lez.ZoneRecord:
            return build_lez.ZoneRecord(
                zone_id=zid, country=country, name=name, kind="lez", flags=set(),
                diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None, sticker="",
                weight_min_tonnes=None, charge="", hours="", valid_from="", valid_to="",
                source="OpenStreetMap" if zid.startswith("osm:") else "Official",
                checked_date="2026-12-31", url="", rule_note="",
                polygons=[build_lez.build_ring_polygon(box(lon, 45.0, lon + 0.1, 45.1), [])],
            )

        ref_zones = [
            zrec("osm:r14980", "DE", "Berlin"),
            zrec("osm:r4016166", "DE", "München"),
            zrec("osm:r271888", "DE", "Stuttgart"),
            zrec("osm:r7538499", "DE", "Frankfurt"),
            zrec("osm:r7966961", "BE", "Antwerpen"),
            zrec("osm:r7966939", "BE", "Bruxelles"),
            zrec("osm:r9626436", "BE", "Gent"),
            zrec("osm:r9979634", "FR", "Grand Paris"),
            zrec("osm:r3937563", "GB", "London LEZ"),
            zrec("gb:london-ulez", "GB", "London ULEZ"),
            zrec("osm:r9633879", "IT", "Milano Area B"),
            zrec("osm:r18957600", "IT", "Milano Area C"),
            zrec("osm:r17792822", "PL", "Warszawa"),
            zrec("nl:amsterdam", "NL", "Amsterdam"),
            zrec("es:madrid#1", "ES", "Madrid ZBE", lon=-3.7),
            zrec("es:barcelona", "ES", "Barcelona ZBE", lon=2.1),
            zrec("osm:es-old", "ES", "ES OSM", lon=0.5),
            zrec("fr:244200770-ZFE-002", "FR", "Saint-Étienne"),
        ] + [zrec(f"osm:de-{i}", "DE", f"DE Zone {i}") for i in range(20)] + [
            zrec(f"es:extra-{i}", "ES", f"ES Extra {i}", lon=1.0 + i * 0.2) for i in range(90)
        ]

        with tempfile.TemporaryDirectory() as td:
            ref_path = pathlib.Path(td) / "ref-lez.tsv.gz"
            ref_path.write_bytes(gzip.compress(build_lez.serialize_lez_tsv(ref_zones, "2026-12-31").encode("utf-8")))

            osm_all = [z for z in ref_zones if z.zone_id.startswith("osm:")]
            fr_all = [z for z in ref_zones if z.country == "FR" and not z.zone_id.startswith("osm:")]
            nl_all = [z for z in ref_zones if z.country == "NL"]
            es_all = [z for z in ref_zones if z.country == "ES" and not z.zone_id.startswith("osm:")]
            extra_all = [z for z in ref_zones if z.zone_id == "gb:london-ulez"]

            # Clean pass when ES Atlas supersedes osm:es-old and phase suffixes transition (es:madrid#1 -> es:madrid, ZFE-002 -> ZFE-003).
            es_next = [
                zrec("es:madrid", "ES", "Madrid ZBE", lon=-3.7) if z.zone_id == "es:madrid#1" else z
                for z in es_all
            ]
            fr_next = [zrec("fr:244200770-ZFE-003", "FR", "Saint-Étienne")]
            shapes = [z.polygons for z in ref_zones if z.zone_id == "osm:es-old"]
            merged = build_lez.merge_official_and_osm(
                osm_all, fr_next, nl_all, es_zones=es_next, es_in_force_shapes=shapes,
                extra_zones=extra_all, reference_path=ref_path,
            )
            self.assertNotIn("osm:es-old", {z.zone_id for z in merged})

            # Partial Overpass response still keeping > 100 zones and all 11 anchor city names
            # must fail when it drops multiple osm:de-* IDs.
            osm_partial = [z for z in osm_all if not (z.zone_id.startswith("osm:de-") and int(z.zone_id.split("-")[1]) < 8)]
            with self.assertRaisesRegex(RuntimeError, "DE|osm:de-"):
                build_lez.merge_official_and_osm(
                    osm_partial, fr_all, nl_all, es_zones=es_all, extra_zones=extra_all, reference_path=ref_path,
                )

            # Dropping a whole small country (IT) must fail even with > 100 zones and anchor names.
            osm_no_it = [z for z in osm_all if z.country != "IT"]
            with self.assertRaisesRegex(RuntimeError, "IT|osm:r9633879"):
                build_lez.merge_official_and_osm(
                    osm_no_it, fr_all, nl_all, es_zones=es_all, extra_zones=extra_all, reference_path=ref_path,
                )

            # Replacing Antwerpen's core ID with another zone named Antwerpen must still fail on the missing anchor ID.
            osm_swapped_be = [
                zrec("osm:r9999999", "BE", "Antwerpen") if z.zone_id == "osm:r7966961" else z
                for z in osm_all
            ]
            with self.assertRaisesRegex(RuntimeError, "osm:r7966961"):
                build_lez.merge_official_and_osm(
                    osm_swapped_be, fr_all, nl_all, es_zones=es_all, extra_zones=extra_all, reference_path=ref_path,
                )

            # Even when per-country counts stay >= 85%, missing more than max_missing_osm
            # bundled osm:* IDs must fail loudly.
            # Add extra ES/NL zones in ref so per-country floor tolerates small drops while > max_missing_osm triggers.
            extra_osm_refs = [zrec(f"osm:gb-{i}", "GB", f"GB Zone {i}") for i in range(1, 30)]
            big_ref = ref_zones + extra_osm_refs
            big_ref_path = pathlib.Path(td) / "big-ref-lez.tsv.gz"
            big_ref_path.write_bytes(
                gzip.compress(build_lez.serialize_lez_tsv(big_ref, "2026-12-31").encode("utf-8"))
            )
            # Dropping 4 GB + 2 DE IDs leaves DE 22/24 (92%) and GB 26/30 (87%), passing country floors,
            # while missing 6 osm:* IDs > max_missing_osm (min(4, ...)=4) must fail.
            osm_six_missing = [
                z
                for z in (osm_all + extra_osm_refs)
                if z.zone_id not in {"osm:de-0", "osm:de-1", "osm:gb-1", "osm:gb-2", "osm:gb-3", "osm:gb-4"}
            ]
            with self.assertRaisesRegex(RuntimeError, r"missing 6/.*osm:\*"):
                build_lez.merge_official_and_osm(
                    osm_six_missing, fr_all, nl_all, es_zones=es_all, extra_zones=extra_all, reference_path=big_ref_path,
                )

            # Expired reference phases (valid_to < build date) must be ignored in country floors
            # so year-boundary rollovers do not eat into coverage headroom.
            fr_expired_ref = [
                build_lez.ZoneRecord(
                    zone_id=f"fr:old-{i}", country="FR", name=f"FR Old {i}", kind="lez", flags=set(),
                    diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None, sticker="",
                    weight_min_tonnes=None, charge="", hours="", valid_from="2025-01-01", valid_to="2026-12-31",
                    source="Official", checked_date="2026-12-31", url="", rule_note="",
                    polygons=[build_lez.build_ring_polygon(box(2.0, 45.0, 2.1, 45.1), [])],
                )
                for i in range(4)
            ]
            fr_active_only = [
                zrec(f"fr:active-{i}", "FR", f"FR Active {i}") for i in range(4)
            ] + [zrec("fr:244200770-ZFE-003", "FR", "Saint-Étienne")]
            rollover_ref_path = pathlib.Path(td) / "rollover-ref.tsv.gz"
            rollover_ref_zones = ref_zones + fr_active_only + fr_expired_ref
            rollover_ref_path.write_bytes(
                gzip.compress(build_lez.serialize_lez_tsv(rollover_ref_zones, "2026-12-31").encode("utf-8"))
            )
            # On 2027-01-02 the 4 expired rows are absent and 1 active FR zone is dropped (leaving 6 of 7 active).
            # Counting expired rows (11 FR rows -> floor 10) would fail; skipping expired rows passes (7 -> floor 6).
            merged_2027 = build_lez.merge_official_and_osm(
                osm_all, fr_active_only, nl_all, es_zones=es_all, extra_zones=extra_all,
                reference_path=rollover_ref_path, checked_date="2027-01-02",
            )
            self.assertEqual(6, sum(1 for z in merged_2027 if z.country == "FR"))

            # Missing reference file path and empty --reference-lez path fail with RuntimeError.
            with self.assertRaisesRegex(RuntimeError, "Missing reference LEZ dataset"):
                build_lez.merge_official_and_osm(
                    osm_all, fr_all, nl_all, es_zones=es_all, extra_zones=extra_all,
                    reference_path=pathlib.Path(td) / "does-not-exist.tsv.gz",
                )
            # An empty --reference-lez fails before any source is fetched (this test stays offline).
            from unittest import mock

            with (
                mock.patch.object(build_lez, "http_get", side_effect=AssertionError("fetched a source")),
                self.assertRaisesRegex(RuntimeError, "Empty --reference-lez"),
            ):
                build_lez.main(["--reference-lez", ""])

            # Default comparison uses the bundled repository lez.tsv.gz when present.
            if build_lez.DEFAULT_BUNDLED_LEZ_PATH.exists():
                with self.assertRaisesRegex(RuntimeError, "too small|coverage too low|missing"):
                    build_lez.merge_official_and_osm(
                        osm_all, fr_all, nl_all, es_zones=es_all, extra_zones=extra_all,
                    )

    def test_uba_repealed_german_zones_count_as_superseded(self) -> None:
        import contextlib
        import gzip
        import io
        import json
        import tempfile
        from unittest import mock

        def de_way(wid: int, name: str, lon: float = 10.0, lat: float = 50.0) -> dict:
            return {
                "type": "way",
                "id": wid,
                "tags": {"name": name, "boundary": "low_emission_zone", "access": "green_sticker_germany"},
                "geometry": _box_ring(lon, lat, lon + 0.05, lat + 0.05),
            }

        def be_way(wid: int, name: str, lon: float, lat: float) -> dict:
            return {
                "type": "way",
                "id": wid,
                "tags": {"name": name, "boundary": "low_emission_zone"},
                "geometry": _box_ring(lon, lat, lon + 0.05, lat + 0.05),
            }

        def extra_zone(zid: str, country: str, name: str, lon: float = 2.0) -> build_lez.ZoneRecord:
            return build_lez.ZoneRecord(
                zone_id=zid,
                country=country,
                name=name,
                kind="lez",
                flags=set(),
                diesel_min_euro=None,
                petrol_min_euro=None,
                other_min_euro=None,
                sticker="",
                weight_min_tonnes=None,
                charge="",
                hours="",
                valid_from="",
                valid_to="",
                source="Official",
                checked_date="2027-01-02",
                url="",
                rule_note="",
                polygons=[
                    build_lez.build_ring_polygon(
                        [(lon, 41.0), (lon + 0.1, 41.0), (lon + 0.1, 41.1), (lon, 41.1), (lon, 41.0)],
                        [],
                    )
                ],
            )

        with tempfile.TemporaryDirectory() as td:
            root = pathlib.Path(td)
            uba_p = root / "uba.html"
            uba_p.write_text(_sample_uba_html(), encoding="utf-8")
            uba = build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")

            # 6 German zones in the reference dataset that UBA lists as repealed (`AltStadt0`..`AltStadt5`).
            repealed_ways = [de_way(9000 + i, f"Umweltzone AltStadt{i}", lon=8.0 + i * 0.1) for i in range(6)]
            active_de_ways = [
                de_way(14980, "Umweltzone Berlin", lon=13.3, lat=52.5),
                de_way(4016166, "Umweltzone München", lon=11.5, lat=48.1),
                de_way(271888, "Umweltzone Stuttgart", lon=9.1, lat=48.7),
                de_way(7538499, "Umweltzone Frankfurt", lon=8.6, lat=50.1),
            ] + [de_way(8000 + i, f"Umweltzone Stadt{i}", lon=7.0 + i * 0.1, lat=51.0) for i in range(18)]
            be_ways = [
                be_way(7966961, "Antwerpen", lon=4.4, lat=51.2),
                be_way(7966939, "Bruxelles", lon=4.35, lat=50.85),
                be_way(9626436, "Gent", lon=3.7, lat=51.05),
            ]
            overpass_all = {"elements": active_de_ways + be_ways + repealed_ways}
            # Include all 11 anchor names and >= 100 zones total so only UBA repeals differ.
            es_anchor_and_filler = [
                extra_zone("es:madrid", "ES", "Madrid ZBE", lon=-3.7),
                extra_zone("es:barcelona", "ES", "Barcelona ZBE", lon=2.1),
            ] + [extra_zone(f"es:filler-{i}", "ES", f"ES Filler {i}", lon=1.0 + i * 0.2) for i in range(90)]
            fr_zones = [extra_zone("fr:paris", "FR", "Grand Paris")]
            nl_zones = [extra_zone("nl:amsterdam", "NL", "Amsterdam")]
            uk_ulez = extra_zone("gb:london-ulez", "GB", "London ULEZ")
            stuttgart_inner = extra_zone("de:stuttgart-kleine-umweltzone", "DE", "Kleine Umweltzone Stuttgart", lon=9.18)

            ref_zones = (
                fr_zones
                + nl_zones
                + es_anchor_and_filler
                + [uk_ulez, stuttgart_inner]
                + build_lez.parse_overpass_zones(overpass_all, uba, "2026-12-31")
            )
            ref_p = root / "ref-lez.tsv.gz"
            ref_p.write_bytes(gzip.compress(build_lez.serialize_lez_tsv(ref_zones, "2026-12-31").encode("utf-8")))

            overpass_p = root / "overpass.json"
            darmstadt_p = root / "darmstadt.json"
            stuttgart_p = root / "stuttgart.json"
            fr_aires_p = root / "fr-aires.json"
            fr_ids_p = root / "fr-ids.csv"
            ndw_p = root / "ndw.xml.gz"
            es_atlas_p = root / "es-atlas.json"
            uk_ulez_p = root / "uk-ulez.json"
            cuts_p = root / "cuts.tsv"
            for p, content in (
                (darmstadt_p, '{"elements": [{"type": "node", "id": 1, "lon": 0.0, "lat": 0.0}]}'),
                (stuttgart_p, '{"elements": [{"type": "node", "id": 1, "lon": 0.0, "lat": 0.0}]}'),
                (fr_aires_p, "{}"),
                (fr_ids_p, ""),
                (es_atlas_p, "{}"),
                (uk_ulez_p, "{}"),
            ):
                p.write_text(content, encoding="utf-8")
            ndw_p.write_bytes(gzip.compress(b""))
            cuts_p.write_text("", encoding="utf-8")
            out_p = root / "out.tsv.gz"

            def run_build(elements: list[dict], uba_path: pathlib.Path = uba_p, *extra: str) -> str:
                overpass_p.write_text(json.dumps({"elements": elements}), encoding="utf-8")
                with (
                    contextlib.redirect_stdout(io.StringIO()),
                    mock.patch.object(build_lez, "http_get", side_effect=AssertionError("fetched a source")),
                    mock.patch.object(build_lez, "fetch_overpass", side_effect=AssertionError("fetched Overpass")),
                    mock.patch.object(build_lez, "parse_excluded_cuts_table", return_value=({}, {})),
                    mock.patch.object(build_lez, "check_excluded_cut_source_shapes"),
                    mock.patch.object(build_lez, "apply_excluded_motorways", side_effect=lambda z, _c: z),
                    mock.patch.object(build_lez, "validate_built_zones"),
                    mock.patch.object(build_lez, "parse_fr_aires", return_value=fr_zones),
                    mock.patch.object(build_lez, "parse_ndw_xml", return_value=nl_zones),
                    mock.patch.object(build_lez, "parse_es_atlas", return_value=(es_anchor_and_filler, [])),
                    mock.patch.object(build_lez, "parse_uk_ulez", return_value=uk_ulez),
                    mock.patch.object(build_lez, "parse_stuttgart_inner_zone", return_value=stuttgart_inner),
                ):
                    self.assertEqual(
                        0,
                        build_lez.main(
                            [
                                "--date", "2027-01-02",
                                "--uba", str(uba_path),
                                "--fr-aires", str(fr_aires_p),
                                "--fr-ids", str(fr_ids_p),
                                "--ndw", str(ndw_p),
                                "--es-atlas", str(es_atlas_p),
                                "--uk-ulez", str(uk_ulez_p),
                                "--overpass", str(overpass_p),
                                "--darmstadt", str(darmstadt_p),
                                "--stuttgart-inner", str(stuttgart_p),
                                "--cuts", str(cuts_p),
                                "--reference-lez", str(ref_p),
                                "--out", str(out_p),
                                *extra,
                            ]
                        ),
                    )
                return gzip.decompress(out_p.read_bytes()).decode("utf-8")

            # Case 1: repealed zones that OpenStreetMap still has stay in the file.
            built_text = run_build(active_de_ways + be_ways + repealed_ways)
            for i in range(6):
                self.assertIn(f"osm:w{9000 + i}", built_text)

            # Case 2: all 6 gone from OpenStreetMap, each with an exact name and a past date: superseded (> 4 missing passes).
            built_text = run_build(active_de_ways + be_ways)
            for i in range(6):
                self.assertNotIn(f"osm:w{9000 + i}", built_text)

            # Case 3: dropping 5 active DE osm:* zones still fails DE coverage.
            with self.assertRaisesRegex(RuntimeError, r"coverage too low for DE"):
                run_build(active_de_ways[:-5] + be_ways)

            # Case 4: dropping 2 active DE zones passes the DE floor and fails osm:* retention, whose
            # missing X/Y denominator leaves out the 6 repealed zones (25 active osm:* ref IDs, not 31).
            with self.assertRaisesRegex(RuntimeError, r"missing 2/25 reference osm:\* zone IDs"):
                run_build(active_de_ways[:-2] + be_ways)

            # Case 5: only a whole-cell single valid D.M.YYYY / DD.MM.YYYY date (optional trailing dot)
            # that is checked_date or earlier counts as repealed; anything else stays unrepealed.
            for label, cell in (
                ("future", "01.06.2027"),
                ("single-digit future", "1.6.2027"),
                ("blank", ""),
                ("dash", "-"),
                ("two dates", "01.03.2023 (verschoben auf 01.06.2027)"),
                ("two dates single-digit second", "01.03.2023 (verschoben auf 1.6.2027)"),
                ("second date in words", "1.3.2023 (verschoben auf 1. Juni 2027)"),
                ("second date ISO", "01.03.2023 (verschoben auf 2027-06-01)"),
                ("second date short year", "01.03.2023 (verschoben auf 01.06.27)"),
                ("second date spaced", "1.3.2023 (verschoben auf 1. 6. 2027)"),
                ("qualified past date", "1.3.2023 (ausgesetzt)"),
                ("short range", "1.3.-1.6.2024"),
                ("abbreviated day range", "1.-15.6.2024"),
                ("bis range in words", "1.3.2023 bis 1. Juni 2027"),
                ("no date", "keine Angabe"),
                ("impossible date", "31.02.2024"),
                ("version-like dotted numbers", "1.2.3.2024"),
                ("trailing dotted digit", "1.6.2024.5"),
                ("ISO date", "2024-01-01"),
            ):
                with self.subTest(repeal_cell=label):
                    later_uba = build_lez.parse_uba_html(
                        _sample_uba_html().replace(
                            _uba_row("BW", "AltStadt0", "aufgehoben", "01.01.2013", repeal_date="01.01.2024"),
                            _uba_row("BW", "AltStadt0", "aufgehoben", "01.01.2013", repeal_date=cell),
                        ),
                        "2027-01-02",
                    )
                    self.assertNotIn("altstadt0", later_uba.repealed_cities)
                    self.assertIn("altstadt1", later_uba.repealed_cities)
                    # osm:w9000 is missing and not excused (3/26), the other 5 repealed zones are.
                    merged = [z for z in ref_zones if z.zone_id not in {f"osm:w{9000 + i}" for i in range(6)} | {"osm:w8016", "osm:w8017"}]
                    with self.assertRaisesRegex(RuntimeError, r"missing 3/26 reference osm:\*"):
                        build_lez.validate_merged_coverage(merged, reference_path=ref_p, uba=later_uba, checked_date="2027-01-02")
            # On its repeal date (including single-digit D.M.YYYY, trailing period, and surrounding spaces) the date counts.
            for repeal_cell, check_day in (
                ("01.06.2027", "2027-06-01"),
                ("1.6.2027", "2027-06-01"),
                ("1.6.2024.", "2027-01-02"),
                (" 1.6.2024 ", "2027-01-02"),
            ):
                on_the_day = build_lez.parse_uba_html(
                    _sample_uba_html().replace(
                        _uba_row("BW", "AltStadt0", "aufgehoben", "01.01.2013", repeal_date="01.01.2024"),
                        _uba_row("BW", "AltStadt0", "aufgehoben", "01.01.2013", repeal_date=repeal_cell),
                    ),
                    check_day,
                )
                self.assertIn("altstadt0", on_the_day.repealed_cities)

            # Case 6: more than MAX_UBA_REPEALED_DE_PER_RUN (7 > 6) repealed reference zones fail unless --allow-mass-uba-repeals.
            mass_uba_p = root / "uba-mass.html"
            mass_uba_p.write_text(
                _sample_uba_html().replace(
                    _uba_row("NRW", "Stadt17", "aktiv", "01.07.2014", "https://nrw.example/uwz"),
                    _uba_row("NRW", "Stadt17", "aufgehoben", "01.07.2014", repeal_date="01.01.2027"),
                ),
                encoding="utf-8",
            )
            with self.assertRaisesRegex(RuntimeError, r"UBA repealed 7 German reference zones.*--allow-mass-uba-repeals"):
                run_build(active_de_ways[:-1] + be_ways, mass_uba_p)
            run_build(active_de_ways[:-1] + be_ways, mass_uba_p, "--allow-mass-uba-repeals")

    def test_uba_repeal_excuses_only_an_exact_city_name(self) -> None:
        import gzip
        import tempfile

        def de_zone(zid: str, name: str) -> build_lez.ZoneRecord:
            return build_lez.ZoneRecord(
                zone_id=zid, country="DE", name=name, kind="lez", flags=set(),
                diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None,
                sticker="de_green", weight_min_tonnes=None, charge="", hours="24/7",
                valid_from="", valid_to="", source="Test", checked_date="2027-01-02", url="", rule_note="",
                polygons=[build_lez.build_ring_polygon([(8.3, 49.0), (8.4, 49.0), (8.4, 49.1), (8.3, 49.1), (8.3, 49.0)], [])],
            )

        uba = build_lez.parse_uba_html(
            _sample_uba_html().replace(
                "</table></body>",
                _uba_row("NRW", "Halle (Westf.)", "aufgehoben", "01.01.2012", repeal_date="01.01.2023") + "</table></body>",
            ),
            "2027-01-02",
        )
        self.assertIn("halle westf", uba.repealed_cities)
        self.assertNotIn("halle", uba.repealed_cities)
        self.assertIn("karlsruhe", uba.repealed_cities)
        merged = [
            de_zone("osm:r14980", "Umweltzone Berlin"),
            de_zone("osm:r4016166", "Umweltzone München"),
            de_zone("osm:r271888", "Umweltzone Stuttgart"),
            de_zone("de:stuttgart-kleine-umweltzone", "Kleine Umweltzone Stuttgart"),
            de_zone("osm:r7538499", "Umweltzone Frankfurt am Main"),
            de_zone("osm:r7926895", "Umweltzone Köln"),
        ] + [de_zone(f"osm:w{7100 + j}", f"Umweltzone Stadt{j}") for j in range(12)]
        merged += [
            build_lez.ZoneRecord(
                zone_id=f"es:{i}", country="ES", name=n, kind="lez", flags=set(),
                diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None,
                sticker="", weight_min_tonnes=None, charge="", hours="", valid_from="", valid_to="",
                source="Atlas", checked_date="2027-01-02", url="", rule_note="",
                polygons=[build_lez.build_ring_polygon([(0.0, 41.0), (0.1, 41.0), (0.1, 41.1), (0.0, 41.1), (0.0, 41.0)], [])],
            )
            for i, n in enumerate(["Madrid", "Barcelona", "Amsterdam", "Bruxelles", "Antwerpen", "Paris", "London"] + [f"ES{j}" for j in range(90)])
        ]
        with tempfile.TemporaryDirectory() as td:
            # One active zone (Stadt0) is missing too, the most the check lets through; a second missing zone
            # fails unless the repeal excuses it.
            stadt0 = de_zone("osm:w7777", "Umweltzone Stadt0")
            for label, gone, excused in (
                ("exact", de_zone("osm:w1000", "Umweltzone Karlsruhe"), True),
                ("other Halle", de_zone("osm:w1001", "Umweltzone Halle (Saale)"), False),
                ("Halle without its part", de_zone("osm:w1004", "Umweltzone Halle"), False),
                ("compound", de_zone("osm:w1002", "Umweltzone Karlsruhe / Ettlingen"), False),
                ("more words", de_zone("osm:w1003", "Umweltzone Karlsruhe Innenstadt"), False),
            ):
                with self.subTest(name=label):
                    ref_p = pathlib.Path(td) / f"ref-{gone.zone_id}.tsv.gz"
                    ref_p.write_bytes(gzip.compress(build_lez.serialize_lez_tsv(merged + [stadt0, gone], "2027-01-02").encode("utf-8")))
                    if excused:
                        build_lez.validate_merged_coverage(merged, reference_path=ref_p, uba=uba, checked_date="2027-01-02")
                    else:
                        with self.assertRaisesRegex(RuntimeError, r"missing 2/\d+ reference osm:\*"):
                            build_lez.validate_merged_coverage(merged, reference_path=ref_p, uba=uba, checked_date="2027-01-02")

    def test_uba_parenthetical_active_city_overrides_same_repealed_but_keeps_sibling(self) -> None:
        html_src = _sample_uba_html().replace(
            "</table></body>",
            _uba_row("ST", "Halle (Saale)", "aktiv", "01.09.2011", "https://st.example/halle")
            + _uba_row("ST", "Halle (Saale)", "aufgehoben", "01.09.2011", repeal_date="01.01.2023")
            + _uba_row("ST", "Halle", "aufgehoben", "01.09.2011", repeal_date="01.01.2023")
            + _uba_row("NRW", "Halle (Westf.)", "aufgehoben", "01.01.2012", repeal_date="01.01.2023")
            + "</table></body>",
        )
        uba = build_lez.parse_uba_html(html_src, "2027-01-02")
        self.assertIn("halle", uba.active_cities)
        self.assertNotIn("halle saale", uba.repealed_cities)
        self.assertNotIn("halle", uba.repealed_cities)
        self.assertIn("halle westf", uba.repealed_cities)

    def test_uba_parser_stops_on_repealed_rows_without_aufhebung_column(self) -> None:
        header = "<tr><th></th><th>Bundesland</th><th>Ort</th><th>Status</th><th>Stufe 1</th><th>Stufe 2</th><th>Stufe 3</th><th>Aufhebung</th><th>Link</th></tr>"
        for label, html_src in (
            ("renamed", _sample_uba_html().replace("<th>Aufhebung</th>", "<th>Ende</th>")),
            ("no header", _sample_uba_html().replace(header, "")),
        ):
            with self.subTest(table=label):
                with self.assertRaisesRegex(RuntimeError, "no column headed 'Aufhebung'"):
                    build_lez.parse_uba_html(html_src, "2027-01-02")

    def test_excluded_cuts_source_shape_hash_roundtrip_and_drift_detection(self) -> None:
        import contextlib
        import io
        import tempfile
        from unittest import mock

        def _z(zid: str, w: float, s: float, e: float, n: float) -> build_lez.ZoneRecord:
            return build_lez.ZoneRecord(
                zone_id=zid, country="XX", name=zid, kind="lez", flags=set(),
                diesel_min_euro=None, petrol_min_euro=None, other_min_euro=None,
                sticker="", weight_min_tonnes=None, charge="", hours="24/7",
                valid_from="", valid_to="", source="Test", checked_date="2026-12-31",
                url="https://example.org/", rule_note="",
                polygons=build_lez._geojson_geom_to_polygons(
                    {"type": "Polygon", "coordinates": [[[w, s], [e, s], [e, n], [w, n], [w, s]]]}
                ),
            )

        zones = [
            _z("osm:r14980", 13.26, 52.46, 13.48, 52.56),
            _z("fr:243300316-ZFE-001", -0.70, 44.80, -0.55, 44.90),
            _z("fr:244200770-ZFE-003", 4.35, 45.40, 4.45, 45.48),
            _z("osm:r9979634", 2.20, 48.80, 2.45, 48.95),
            _z("osm:r3937563", -0.55, 51.40, 0.10, 51.60),
            _z("gb:london-ulez", -0.55, 51.40, 0.10, 51.60),
        ]
        motorways = {
            "elements": [
                {"type": "way", "id": 1, "tags": {"highway": "motorway", "ref": "A 100"}, "geometry": [{"lon": 13.2848, "lat": 52.509}, {"lon": 13.2848, "lat": 52.511}]},
                {"type": "way", "id": 3, "tags": {"highway": "motorway", "ref": "A 630"}, "geometry": [{"lon": -0.662115, "lat": 44.855}, {"lon": -0.662115, "lat": 44.858}]},
                {"type": "way", "id": 4, "tags": {"highway": "trunk", "ref": "N 88"}, "geometry": [{"lon": 4.412355, "lat": 45.454}, {"lon": 4.412355, "lat": 45.457}]},
                {"type": "way", "id": 5, "tags": {"highway": "motorway", "ref": "A 86"}, "geometry": [{"lon": 2.35587, "lat": 48.921}, {"lon": 2.35587, "lat": 48.924}]},
                {"type": "way", "id": 6, "tags": {"highway": "motorway", "ref": "M25"}, "geometry": [{"lon": -0.495215, "lat": 51.473}, {"lon": -0.495215, "lat": 51.476}]},
            ]
        }
        tsv = build_lez.serialize_excluded_cuts_tsv(zones, motorways, "2026-12-31")
        cuts, hashes = build_lez.parse_excluded_cuts_table(tsv)
        self.assertEqual(set(cuts.keys()), set(hashes.keys()))
        for prefix, digest in hashes.items():
            self.assertRegex(digest, r"^[0-9a-f]{64}$", prefix)

        # Malformed source-shape hash column must fail parsing.
        bad_hash_lines = []
        for line in tsv.splitlines():
            f = line.split("\t")
            if f[0] == "S" and f[1] == "osm:r14980":
                f[-1] = "not-a-sha256"
            bad_hash_lines.append("\t".join(f))
        with self.assertRaisesRegex(RuntimeError, "shape hash"):
            build_lez.parse_excluded_cuts_tsv("\n".join(bad_hash_lines) + "\n")

        # Matching shapes emit no warning; expanded Berlin polygon triggers a clear drift warning and strict failure.
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            build_lez.check_excluded_cut_source_shapes(zones, hashes, strict=False)
        self.assertEqual("", buf.getvalue())

        drifted = [_z("osm:r14980", 13.25, 52.45, 13.49, 52.57) if z.zone_id == "osm:r14980" else z for z in zones]
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            build_lez.check_excluded_cut_source_shapes(drifted, hashes, strict=False)
        self.assertIn("::warning::", buf.getvalue())
        self.assertIn("osm:r14980", buf.getvalue())
        with contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaisesRegex(RuntimeError, "osm:r14980"):
                build_lez.check_excluded_cut_source_shapes(drifted, hashes, strict=True)

        # Duplicate phase zones sharing a polygon keep the exact same source-shape hash.
        two_phase_same_poly = zones + [_z("fr:244200770-ZFE-002", 4.35, 45.40, 4.45, 45.48)]
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            build_lez.check_excluded_cut_source_shapes(two_phase_same_poly, hashes, strict=True)
        self.assertEqual("", buf.getvalue())

        # Missing hash fails when strict=True, and --strict-cut-shapes triggers the check in main().
        with contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaisesRegex(RuntimeError, "no source shape hash"):
                build_lez.check_excluded_cut_source_shapes(zones, {}, strict=True)
        with tempfile.TemporaryDirectory() as td:
            cuts_p = pathlib.Path(td) / "cuts.tsv"
            cuts_p.write_text(
                "\n".join(line.rsplit("\t", 1)[0] if line.startswith("S\t") else line for line in tsv.splitlines()) + "\n",
                encoding="utf-8",
            )
            with (
                contextlib.redirect_stdout(io.StringIO()),
                mock.patch.object(build_lez, "http_get", return_value=b""),
                mock.patch.object(build_lez, "parse_uba_html", return_value=build_lez.parse_uba_html(_sample_uba_html(), "2027-01-02")),
                mock.patch.object(build_lez, "fetch_fr_live", return_value=({}, "")),
                mock.patch.object(build_lez, "parse_fr_aires", return_value=[]),
                mock.patch.object(build_lez.gzip, "decompress", return_value=b""),
                mock.patch.object(build_lez, "parse_ndw_xml", return_value=[]),
                mock.patch.object(build_lez.json, "loads", return_value={}),
                mock.patch.object(build_lez, "parse_es_atlas", return_value=([], [])),
                mock.patch.object(build_lez, "parse_uk_ulez", return_value=zones[-1]),
                mock.patch.object(build_lez, "fetch_overpass", return_value={"elements": []}),
                mock.patch.object(build_lez, "parse_stuttgart_inner_zone", return_value=zones[-1]),
                mock.patch.object(build_lez, "parse_overpass_zones", return_value=[]),
                mock.patch.object(build_lez, "merge_official_and_osm", return_value=zones),
            ):
                with self.assertRaisesRegex(RuntimeError, "no source shape hash"):
                    build_lez.main(
                        ["--cuts", str(cuts_p), "--reference-lez", "none", "--strict-cut-shapes", "--out", str(pathlib.Path(td) / "out.tsv.gz")]
                    )

    def test_main_refuses_bad_arguments_before_fetching_any_source(self) -> None:
        import contextlib
        import io
        import os
        import re
        import tempfile
        from unittest import mock

        with tempfile.TemporaryDirectory() as td:
            present = pathlib.Path(td) / "present.json"
            present.write_text("{}", encoding="utf-8")
            missing = pathlib.Path(td) / "missing.json"
            motorways = pathlib.Path(td) / "motorways.json"
            motorways.write_text('{"elements": [{"type": "way", "id": 1}]}', encoding="utf-8")
            broken_link = pathlib.Path(td) / "broken-link"
            broken_link.symlink_to(pathlib.Path(td) / "gone" / "target")
            read_only = pathlib.Path(td) / "read-only.tsv.gz"
            read_only.write_bytes(b"")
            read_only.chmod(0o444)
            unreadable = pathlib.Path(td) / "unreadable.json"
            unreadable.write_text("{}", encoding="utf-8")
            unreadable.chmod(0o000)
            read_only_dir = pathlib.Path(td) / "read-only-dir"
            read_only_dir.mkdir()
            read_only_dir.chmod(0o555)
            read_only_link = pathlib.Path(td) / "read-only-link"
            read_only_link.symlink_to(read_only_dir / "target")
            loop_a = pathlib.Path(td) / "loop-a"
            loop_b = pathlib.Path(td) / "loop-b"
            loop_a.symlink_to(loop_b)
            loop_b.symlink_to(loop_a)
            broken_into_loop = pathlib.Path(td) / "broken-into-loop"
            broken_into_loop.symlink_to(loop_a / "target")
            os.symlink("missing_dir/", pathlib.Path(td) / "broken-trailing-slash")
            cuts_file = pathlib.Path(td) / "cuts.tsv"
            cuts_file.write_text("", encoding="utf-8")
            link_to_cuts = pathlib.Path(td) / "link-to-cuts"
            link_to_cuts.symlink_to(cuts_file)
            link_to_present = pathlib.Path(td) / "link-to-present"
            link_to_present.symlink_to(present)
            unsearchable_dir = pathlib.Path(td) / "unsearchable-dir"
            unsearchable_dir.mkdir()
            unsearchable_child = unsearchable_dir / "child.json"
            unsearchable_child.write_text("{}", encoding="utf-8")
            unsearchable_dir.chmod(0o000)
            bad_args = [
                # A date that is no YYYY-MM-DD compares wrongly as a string: 2026/12/31 sorts after every ISO date.
                (["--date", "2026/12/31"], "Invalid --date"),
                (["--date", "31.12.2026"], "Invalid --date"),
                (["--date", "2026-02-30"], "Invalid --date"),
                (["--date", ""], "Invalid --date"),
                (["--date", "2026-12-31T00:00"], "Invalid --date"),
                # A reference that is missing or a folder.
                (["--reference-lez", str(missing)], "Missing reference LEZ dataset"),
                (["--reference-lez", td], "--reference-lez is a folder"),
                # One of the two French files alone would silently fetch the live French data.
                (["--reference-lez", "none", "--fr-aires", str(present)], "--fr-aires and --fr-ids"),
                (["--reference-lez", "none", "--fr-ids", str(present)], "--fr-aires and --fr-ids"),
                # A given input file that is missing fails before any other source is fetched.
                (["--reference-lez", "none", "--es-atlas", str(missing)], "--es-atlas"),
                (["--reference-lez", "none", "--overpass", td], "--overpass is a folder"),
                (["--reference-lez", "none", "--write-cuts", str(pathlib.Path(td) / "cuts.tsv"), "--motorways", str(missing)], "--motorways"),
                # Symlink loops as input or output fail before any source is fetched.
                (["--reference-lez", "none", "--es-atlas", str(loop_a)], "--es-atlas is a symlink loop"),
                (["--reference-lez", "none", "--es-atlas", str(loop_a / "in.json")], "--es-atlas lies below a symlink loop"),
                (["--reference-lez", "none", "--out", str(loop_a)], "--out is a symlink loop"),
                (["--reference-lez", "none", "--out", str(loop_a / "out.tsv.gz")], "--out lies below a symlink loop"),
                (["--reference-lez", "none", "--out", str(broken_into_loop)], "symlink loop"),
                # An output that can never be written: a folder, or a path below a file.
                (["--reference-lez", "none", "--out", td], "--out is a folder"),
                (["--reference-lez", "none", "--out", str(present / "out.tsv.gz")], "--out lies below a file"),
                (["--reference-lez", "none", "--write-cuts", td, "--motorways", str(motorways)], "--write-cuts is a folder"),
                (["--reference-lez", "none", "--write-cuts", str(present / "a" / "cuts.tsv"), "--motorways", str(motorways)], "--write-cuts lies below a file"),
                # An output below a broken link, or a broken link into a missing folder: the writer cannot create either.
                (["--reference-lez", "none", "--out", str(broken_link / "out.tsv.gz")], "--out lies below a broken link"),
                (["--reference-lez", "none", "--out", str(broken_link)], "--out is a broken link into a folder that does not exist"),
                (["--reference-lez", "none", "--out", str(pathlib.Path(td) / "broken-trailing-slash")], "--out is a broken link into a folder that does not exist"),
                # A cuts table that is missing or a folder.
                (["--reference-lez", "none", "--cuts", str(missing)], "Missing checked-in motorway cuts file"),
                (["--reference-lez", "none", "--cuts", td], "--cuts is a folder"),
                # --out or --write-cuts pointing at another input file (directly or via symlink) must be refused early.
                (["--reference-lez", "none", "--cuts", str(cuts_file), "--out", str(cuts_file)], "--out cannot point to input --cuts"),
                (["--reference-lez", "none", "--cuts", str(cuts_file), "--out", str(link_to_cuts)], "--out cannot point to input --cuts"),
                (["--reference-lez", "none", "--es-atlas", str(present), "--out", str(present)], "--out cannot point to input --es-atlas"),
                (["--reference-lez", "none", "--es-atlas", str(present), "--out", str(link_to_present)], "--out cannot point to input --es-atlas"),
                (["--reference-lez", str(present), "--write-cuts", str(present), "--motorways", str(motorways)], "--write-cuts cannot point to input --reference-lez"),
                (["--reference-lez", str(present), "--write-cuts", str(link_to_present), "--motorways", str(motorways)], "--write-cuts cannot point to input --reference-lez"),
                (["--reference-lez", "none", "--write-cuts", str(motorways), "--motorways", str(motorways)], "--write-cuts cannot point to input --motorways"),
            ]
            if os.geteuid() != 0:
                # Root reads/writes anywhere, so these hold only for another user.
                bad_args += [
                    (["--reference-lez", str(unreadable)], "--reference-lez is not readable"),
                    (["--reference-lez", "none", "--es-atlas", str(unreadable)], "--es-atlas is not readable"),
                    (["--reference-lez", "none", "--es-atlas", str(unsearchable_child)], "--es-atlas is not readable"),
                    (["--reference-lez", "none", "--cuts", str(unreadable)], "--cuts is not readable"),
                    (["--reference-lez", "none", "--out", str(read_only)], "--out is not writable"),
                    (["--reference-lez", "none", "--out", str(read_only_dir / "new" / "out.tsv.gz")], f"--out lies in a folder that is not writable: {read_only_dir}"),
                    (["--reference-lez", "none", "--out", str(read_only_link)], f"--out lies in a folder that is not writable: {read_only_dir.resolve()}"),
                    (
                        ["--reference-lez", "none", "--write-cuts", str(read_only_dir / "cuts.tsv"), "--motorways", str(motorways)],
                        "--write-cuts lies in a folder that is not writable",
                    ),
                ]
            try:
                for argv, message in bad_args:
                    with self.subTest(argv=argv):
                        with (
                            mock.patch.object(build_lez, "http_get", side_effect=AssertionError("fetched a source")),
                            mock.patch.object(build_lez, "fetch_overpass", side_effect=AssertionError("fetched Overpass")),
                            contextlib.redirect_stdout(io.StringIO()),
                            self.assertRaisesRegex(RuntimeError, re.escape(message)),
                        ):
                            # A test's own --out comes last and wins over this default one.
                            build_lez.main(["--out", str(pathlib.Path(td) / "out.tsv.gz")] + argv)

                # A pipe or device still passes the check and reaches the first fetch, here the UBA page.
                with (
                    mock.patch.object(build_lez, "http_get", side_effect=AssertionError("fetched a source")),
                    self.assertRaisesRegex(AssertionError, "fetched a source"),
                ):
                    build_lez.main(["--reference-lez", "none", "--fr-aires", "/dev/null", "--fr-ids", "/dev/null", "--out", str(pathlib.Path(td) / "out.tsv.gz")])
                # A broken link whose target's folder exists can be written (that creates the target), so it passes too.
                writable_link = pathlib.Path(td) / "writable-link"
                writable_link.symlink_to(pathlib.Path(td) / "built.tsv.gz")
                # A valid symlinked output folder and an existing writable output reached through a link also pass.
                real_out_dir = pathlib.Path(td) / "real-out-dir"
                real_out_dir.mkdir()
                link_out_dir = pathlib.Path(td) / "link-out-dir"
                link_out_dir.symlink_to(real_out_dir)
                existing_writable = real_out_dir / "existing.tsv.gz"
                existing_writable.write_bytes(b"")
                link_to_writable = pathlib.Path(td) / "link-to-writable"
                link_to_writable.symlink_to(existing_writable)
                for valid_out, valid_args in (
                    (writable_link, ["--reference-lez", "none", "--out", str(writable_link)]),
                    (link_out_dir / "out.tsv.gz", ["--reference-lez", "none", "--out", str(link_out_dir / "out.tsv.gz")]),
                    (link_to_writable, ["--reference-lez", "none", "--out", str(link_to_writable)]),
                    # Intentional in-place updates (--out == --reference-lez and --write-cuts == --cuts) remain allowed.
                    (existing_writable, ["--reference-lez", str(existing_writable), "--out", str(existing_writable)]),
                    (cuts_file, ["--reference-lez", "none", "--cuts", str(cuts_file), "--write-cuts", str(cuts_file), "--motorways", str(motorways)]),
                ):
                    with self.subTest(valid_out=valid_out):
                        with (
                            mock.patch.object(build_lez, "http_get", side_effect=AssertionError("fetched a source")),
                            self.assertRaisesRegex(AssertionError, "fetched a source"),
                        ):
                            build_lez.main(valid_args)

                # Even when TMPDIR (the test directory's parent chain) goes through a symlink, read_only_link
                # resolves its target's folder before formatting the error message.
                if os.geteuid() != 0:
                    sym_parent = pathlib.Path(td) / "sym-parent"
                    sym_parent.symlink_to(real_out_dir)
                    sym_ro_dir = sym_parent / "ro"
                    sym_ro_dir.mkdir()
                    sym_ro_dir.chmod(0o555)
                    sym_ro_link = sym_parent / "ro-link"
                    sym_ro_link.symlink_to(sym_ro_dir / "target")
                    try:
                        with (
                            mock.patch.object(build_lez, "http_get", side_effect=AssertionError("fetched a source")),
                            self.assertRaisesRegex(
                                RuntimeError,
                                re.escape(f"--out lies in a folder that is not writable: {sym_ro_dir.resolve()}"),
                            ),
                        ):
                            build_lez.main(["--reference-lez", "none", "--out", str(sym_ro_link)])
                    finally:
                        sym_ro_dir.chmod(0o755)
            finally:
                # Ensure TemporaryDirectory cleanup can remove unreadable/read_only_dir/unsearchable_dir cleanly.
                unreadable.chmod(0o644)
                read_only_dir.chmod(0o755)
                unsearchable_dir.chmod(0o755)

    def test_checked_date_keeps_iso_dates_and_defaults_to_utc_today(self) -> None:
        import datetime as dt
        import types
        from unittest import mock

        self.assertEqual("2026-12-31", build_lez._checked_date("2026-12-31"))
        self.assertEqual("2028-02-29", build_lez._checked_date("2028-02-29"))
        # Without --date the day is UTC's, as on the weekly CI runner, not the machine's local day.
        fake_utc = dt.datetime(2026, 12, 31, 23, 30, tzinfo=dt.timezone.utc)
        fake_local = dt.datetime(2027, 1, 1, 0, 30)
        fake_datetime = mock.Mock(wraps=dt.datetime)
        fake_datetime.now = mock.Mock(side_effect=lambda tz=None: fake_utc if tz == dt.timezone.utc else fake_local)
        fake_date = mock.Mock(wraps=dt.date)
        fake_date.today = mock.Mock(return_value=fake_local.date())
        fake_dt = types.SimpleNamespace(datetime=fake_datetime, date=fake_date, timezone=dt.timezone)
        with mock.patch.object(build_lez, "dt", fake_dt):
            self.assertEqual("2026-12-31", build_lez._checked_date(None))


if __name__ == "__main__":
    unittest.main()
