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


def _uba_row(state: str, city: str, status: str, col4: str = "-", href: str = "") -> str:
    link = f'<a href="{href}">Link</a>' if href else ""
    return (
        f"<tr><td></td><td>{state}</td><td>{city}</td><td>{status}</td>"
        f"<td>{col4}</td><td>-</td><td>-</td><td>{link}</td></tr>"
    )


def _sample_uba_html() -> str:
    rows = [
        _uba_row("Berlin", "Berlin", "aktiv", "01.01.2010", "https://berlin.example/lez"),
        _uba_row("Bayern", "München", "aktiv", "01.10.2012", "https://bayern.example/uwz"),
        _uba_row("Baden-Württemberg", "Stuttgart", "aktiv", "01.01.2012", "https://bw.example/uwz"),
        _uba_row("Hessen", "Frankfurt a.M.", "aktiv", "01.01.2012", "https://hessen.example/uwz"),
        _uba_row("Baden-Württemberg", "Karlsruhe", "aufgehoben", "01.01.2013"),
        _uba_row("Bayern", "Neu-Ulm", "aufgehoben", "01.11.2009"),
    ]
    # Add filler active & repealed rows to satisfy minimum count checks
    for i in range(18):
        rows.append(_uba_row("NRW", f"Stadt{i}", "aktiv", "01.07.2014", "https://nrw.example/uwz"))
    for i in range(10):
        rows.append(_uba_row("BW", f"AltStadt{i}", "aufgehoben", "01.01.2013"))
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
        uba = build_lez.parse_uba_html(_sample_uba_html())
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
            build_lez.parse_uba_html("<html><body><table><tr><td>Broken</td></tr></table></body></html>")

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
        uba = build_lez.parse_uba_html(_sample_uba_html())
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

    def test_repealed_german_zone_is_dropped_and_munich_gets_uba_rule(self) -> None:
        uba = build_lez.parse_uba_html(_sample_uba_html())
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
        self.assertNotIn("Umweltzone Karlsruhe", names)
        munich = next(z for z in zones if z.name == "Umweltzone München")
        self.assertEqual(5, munich.diesel_min_euro)
        self.assertEqual("de_green", munich.sticker)
        self.assertEqual("Umweltbundesamt + OpenStreetMap", munich.source)

    def test_english_frankfurt_name_matches_uba_and_semicolon_urls_clean(self) -> None:
        uba = build_lez.parse_uba_html(_sample_uba_html())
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
        uba = build_lez.parse_uba_html(_sample_uba_html())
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


if __name__ == "__main__":
    unittest.main()
