//! Google Maps links.
//!
//! The place's own point is the `!3d<lat>!4d<lon>` pair in the `data=` part; `@lat,lon,17z` is
//! only the map view, used when nothing better is there. The name is the `/maps/place/<name>/`
//! segment. The CID (Google's place id) comes from `?cid=`, `ftid=` or the feature id
//! `0x…:0x<cid>` in `data=`.

use url::Url;

use crate::coord::{lat_lon, number};
use crate::geo::labelled_point;
use crate::text::decode_segment;
use crate::{MapLink, Point, Provider, RouteStop, TravelMode, parse_stop_text};

/// `google.<tld>`, `www.google.<tld>` or `maps.google.<tld>`, for country domains such as
/// `google.de`, `google.co.uk` and `google.com.tr`.
pub(crate) fn is_google_host(host: &str) -> bool {
    let host = host
        .strip_prefix("www.")
        .or_else(|| host.strip_prefix("maps."))
        .unwrap_or(host);
    let Some(tld) = host.strip_prefix("google.") else {
        return false;
    };
    let labels: Vec<&str> = tld.split('.').collect();
    (1..=2).contains(&labels.len())
        && labels
            .iter()
            .all(|l| (2..=3).contains(&l.len()) && l.bytes().all(|b| b.is_ascii_lowercase()))
}

/// `maps.app.goo.gl/<id>` and `goo.gl/maps/<id>`: the place is behind the redirect.
pub(crate) fn parse_short(url: &Url, host: &str, original: &str) -> Option<MapLink> {
    let path = url.path().trim_matches('/');
    let id = if host == "goo.gl" {
        path.strip_prefix("maps/")?
    } else {
        path
    };
    if id.is_empty() || id.contains('/') {
        return None;
    }
    let mut link = MapLink::new(Provider::Google, original);
    link.needs_redirect = true;
    Some(link)
}

/// `google.navigation:q=lat,lon&mode=d` (Android's navigation intent).
pub(crate) fn parse_navigation(original: &str) -> Option<MapLink> {
    let query = &original["google.navigation:".len()..];
    let mut link = MapLink::new(Provider::Google, original);
    for pair in query.split('&') {
        if let Some(q) = pair.strip_prefix("q=") {
            let q = decode_segment(q);
            match lat_lon(&q) {
                Some(point) => link.point = Some(point),
                None => link.set_query(&q),
            }
        }
    }
    Some(link)
}

pub(crate) fn parse_web(url: &Url, host: &str, original: &str) -> Option<MapLink> {
    let segments: Vec<&str> = url
        .path_segments()
        .map(Iterator::collect)
        .unwrap_or_default();
    // On google.<tld> only /maps is the map; maps.google.<tld> is the map everywhere.
    let maps_host = host.starts_with("maps.");
    let rest: &[&str] = match segments.first() {
        Some(&"maps") => &segments[1..],
        _ if maps_host => &segments[..],
        _ => return None,
    };
    let mut link = MapLink::new(Provider::Google, original);

    // The place's own point, wherever the data part is (path, query or the old #! fragment).
    let raw = original.replace("%21", "!");
    let mut place = data_point(&raw);
    let mut view = None;
    let mut path_point = None;

    match rest.first().copied() {
        Some("place") => {
            if let Some(segment) = rest.get(1).filter(|s| !is_view_or_data(s)) {
                let name = decode_segment(segment);
                match labelled_point(name.trim()) {
                    Some((point, _)) => path_point = Some(point),
                    // Degrees-minutes-seconds names ("10°07'16.8\"N …") are coordinates, not names.
                    None if name.contains('°') => {}
                    None => link.set_name(&name),
                }
            }
        }
        Some("search") => {
            if let Some(segment) = rest.get(1).filter(|s| !is_view_or_data(s)) {
                let text = decode_segment(segment);
                match lat_lon(&text) {
                    Some(point) => path_point = Some(point),
                    None => link.set_query(&text),
                }
            }
        }
        Some("dir") => {
            let dir_segments: Vec<&str> = rest[1..]
                .iter()
                .copied()
                .filter(|s| !is_view_or_data(s))
                .collect();
            let dir_data = parse_dir_data(&raw);
            if let Some(ref data) = dir_data
                && data.travel_mode.is_some()
            {
                link.travel_mode = data.travel_mode;
            }
            if let Some(dest_idx) = dir_segments.iter().rposition(|s| !s.is_empty()) {
                let path_stops = &dir_segments[..=dest_idx];
                let non_empty_indices: Vec<usize> = path_stops
                    .iter()
                    .enumerate()
                    .filter_map(|(i, s)| (!s.is_empty()).then_some(i))
                    .collect();
                let aligned_stops: Option<Vec<Option<&DirStopData>>> = dir_data
                    .as_ref()
                    .filter(|d| !d.stops.is_empty())
                    .and_then(|d| {
                        if d.stops.len() == path_stops.len() {
                            Some(d.stops.iter().map(Some).collect())
                        } else if d.stops.len() == non_empty_indices.len() {
                            let mut mapped = vec![None; path_stops.len()];
                            for (stop, &idx) in d.stops.iter().zip(&non_empty_indices) {
                                mapped[idx] = Some(stop);
                            }
                            Some(mapped)
                        } else {
                            None
                        }
                    });
                let text = decode_segment(dir_segments[dest_idx]);
                match lat_lon(&text) {
                    Some(point) => path_point = Some(point),
                    None => link.set_query(&text),
                }
                if let Some(dest_data) = aligned_stops.as_ref().and_then(|s| s[dest_idx]) {
                    if path_point.is_none() {
                        path_point = dest_data.point;
                    }
                    if link.provider_id.is_none() {
                        link.provider_id = dest_data.cid.clone();
                    }
                }
                if dest_idx > 0 {
                    link.origin = parse_stop_with_data(
                        &decode_segment(dir_segments[0]),
                        aligned_stops.as_ref().and_then(|s| s[0]),
                    );
                    for (i, seg) in dir_segments[1..dest_idx].iter().enumerate() {
                        if !seg.is_empty()
                            && let Some(stop) = parse_stop_with_data(
                                &decode_segment(seg),
                                aligned_stops.as_ref().and_then(|s| s[i + 1]),
                            )
                        {
                            link.waypoints.push(stop);
                        }
                    }
                }
            }
        }
        _ => {}
    }
    for segment in rest {
        if let Some(v) = segment.strip_prefix('@') {
            let (point, zoom) = viewport(v);
            view = view.or(point);
            link.set_zoom(zoom);
        }
    }

    let mut query_point = None;
    for (key, value) in url.query_pairs() {
        match key.as_ref() {
            "origin" | "saddr" => {
                if link.origin.is_none() {
                    link.origin = parse_stop_text(&value);
                }
            }
            "waypoints" => {
                for raw_stop in value.split('|') {
                    if let Some(stop) = parse_stop_text(raw_stop) {
                        link.waypoints.push(stop);
                    }
                }
            }
            "q" | "query" | "daddr" | "destination" => {
                let trimmed = value.trim();
                let target = if key.as_ref() == "daddr" && trimmed.contains(" to:") {
                    let parts: Vec<&str> = trimmed.split(" to:").collect();
                    for stop in &parts[..parts.len().saturating_sub(1)] {
                        if let Some(parsed) = parse_stop_text(stop) {
                            link.waypoints.push(parsed);
                        }
                    }
                    parts.last().copied().unwrap_or(trimmed).trim()
                } else {
                    trimmed
                };
                let value = target.strip_prefix("loc:").unwrap_or(target);
                // "Bahnhofplatz 3, 7000 Chur@46.853582,9.529903": a label and its point.
                let (label, at) = match value.rsplit_once('@') {
                    Some((label, at)) if lat_lon(at).is_some() => (label, Some(at)),
                    _ => (value, None),
                };
                if let Some(point) = at.and_then(lat_lon) {
                    query_point = query_point.or(Some(point));
                    link.set_query(label);
                } else if let Some((point, name)) = labelled_point(label) {
                    query_point = query_point.or(Some(point));
                    if let Some(name) = name {
                        link.set_name(name);
                    }
                } else {
                    link.set_query(label);
                }
            }
            "travelmode" => {
                link.travel_mode = match value.trim().to_ascii_lowercase().as_str() {
                    "driving" => Some(TravelMode::Driving),
                    "walking" => Some(TravelMode::Walking),
                    "bicycling" => Some(TravelMode::Cycling),
                    "transit" => Some(TravelMode::Transit),
                    _ => link.travel_mode,
                };
            }
            "ll" | "center" => view = view.or_else(|| lat_lon(&value)),
            "z" | "zoom" => link.set_zoom(number(&value)),
            "cid" => {
                if value.bytes().all(|b| b.is_ascii_digit()) && !value.is_empty() {
                    link.provider_id = value.parse::<u64>().ok().map(|c| c.to_string());
                }
            }
            "ftid" => link.provider_id = link.provider_id.take().or_else(|| feature_cid(&value)),
            _ => {}
        }
    }
    if link.provider_id.is_none() && !matches!(rest.first().copied(), Some("dir")) {
        link.provider_id = data_feature_cid(&raw);
    }
    place = place.or(query_point).or(path_point);
    link.point_is_view = place.is_none() && view.is_some();
    link.point = place.or(view);
    link.query_names_the_place();
    Some(link)
}

fn is_view_or_data(segment: &str) -> bool {
    segment.starts_with('@') || segment.starts_with("data=") || segment.starts_with("am=")
}

/// `lat,lon,17z` (or `…,247m` for a height in metres: no zoom then).
fn viewport(s: &str) -> (Option<Point>, Option<f64>) {
    let mut parts = s.split(',');
    let (Some(lat), Some(lon)) = (parts.next(), parts.next()) else {
        return (None, None);
    };
    let point = number(lat)
        .zip(number(lon))
        .and_then(|(lat, lon)| Point::new(lat, lon));
    let zoom = parts
        .next()
        .and_then(|z| z.strip_suffix('z'))
        .and_then(number);
    (point, zoom)
}

/// The last `!3d<lat>!4d<lon>` pair: the place in a `data=` part.
fn data_point(s: &str) -> Option<Point> {
    let mut found = None;
    let mut rest = s;
    while let Some(i) = rest.find("!3d") {
        rest = &rest[i + 3..];
        let lat_end = rest.find('!').unwrap_or(rest.len());
        let lat = &rest[..lat_end];
        if let Some(lon) = rest[lat_end..].strip_prefix("!4d") {
            let lon_end = lon.find(['!', '?', '&', '#', '/']).unwrap_or(lon.len());
            if let Some(point) = number(lat)
                .zip(number(&lon[..lon_end]))
                .and_then(|(lat, lon)| Point::new(lat, lon))
            {
                found = Some(point);
            }
        }
    }
    found
}

/// The CID in a feature id `0x<hex>:0x<cid hex>`.
fn feature_cid(s: &str) -> Option<String> {
    let s = s.replace("%3A", ":").replace("%3a", ":");
    let (_, cid) = s.split_once(':')?;
    let hex = cid.strip_prefix("0x")?;
    let end = hex
        .find(|c: char| !c.is_ascii_hexdigit())
        .unwrap_or(hex.len());
    let value = u64::from_str_radix(hex.get(..end)?, 16).ok()?;
    (value != 0).then(|| value.to_string())
}

/// The CID of the feature id `!1s0x…:0x…` in a `data=` part.
fn data_feature_cid(s: &str) -> Option<String> {
    let mut found = None;
    let mut rest = s;
    while let Some(i) = rest.find("!1s0x") {
        rest = &rest[i + 3..];
        let end = rest.find('!').unwrap_or(rest.len());
        if let Some(cid) = feature_cid(&rest[..end]) {
            found = Some(cid);
        }
    }
    found
}

struct DirStopData {
    point: Option<Point>,
    cid: Option<String>,
}

struct DirData {
    stops: Vec<DirStopData>,
    travel_mode: Option<TravelMode>,
}

struct DataField<'a> {
    num: u32,
    kind: char,
    val: &'a str,
    children: Vec<DataField<'a>>,
}

fn split_data_token(tok: &str) -> Option<(u32, char, &str)> {
    let kind_pos = tok.find(|c: char| !c.is_ascii_digit())?;
    if kind_pos == 0 {
        return None;
    }
    let num = tok[..kind_pos].parse::<u32>().ok()?;
    let kind = tok[kind_pos..].chars().next()?;
    let val = &tok[kind_pos + kind.len_utf8()..];
    Some((num, kind, val))
}

fn parse_data_fields<'a>(tokens: &[&'a str], depth: u8) -> Vec<DataField<'a>> {
    if depth > 16 {
        return Vec::new();
    }
    let mut out = Vec::new();
    let mut i = 0;
    while i < tokens.len() {
        let tok = tokens[i];
        i += 1;
        let Some((num, kind, val)) = split_data_token(tok) else {
            continue;
        };
        let children = if kind == 'm' {
            let len = val.parse::<usize>().unwrap_or(0).min(tokens.len() - i);
            let sub = parse_data_fields(&tokens[i..i + len], depth + 1);
            i += len;
            sub
        } else {
            Vec::new()
        };
        out.push(DataField {
            num,
            kind,
            val,
            children,
        });
    }
    out
}

fn data_slice(s: &str) -> Option<&str> {
    let start = s.find("data=")? + "data=".len();
    let rest = &s[start..];
    let end = rest.find(['?', '&', '#', '/']).unwrap_or(rest.len());
    Some(&rest[..end])
}

fn parse_dir_stop(stop: &DataField<'_>) -> DirStopData {
    let coord_children = stop
        .children
        .iter()
        .find(|c| c.num == 2 && c.kind == 'm')
        .map_or(stop.children.as_slice(), |c| c.children.as_slice());
    let lon = coord_children
        .iter()
        .find(|c| c.num == 1 && c.kind == 'd')
        .and_then(|c| number(c.val));
    let lat = coord_children
        .iter()
        .find(|c| c.num == 2 && c.kind == 'd')
        .and_then(|c| number(c.val));
    let point = lat.zip(lon).and_then(|(lat, lon)| Point::new(lat, lon));

    let cid_children = stop
        .children
        .iter()
        .find(|c| c.num == 1 && c.kind == 'm')
        .map_or(stop.children.as_slice(), |c| c.children.as_slice());
    let cid = cid_children
        .iter()
        .find(|c| c.num == 1 && c.kind == 's' && c.val.starts_with("0x"))
        .and_then(|c| feature_cid(c.val));

    DirStopData { point, cid }
}

fn parse_dir_data(s: &str) -> Option<DirData> {
    let payload = data_slice(s)?;
    let tokens: Vec<&str> = payload.split('!').filter(|t| !t.is_empty()).collect();
    let fields = parse_data_fields(&tokens, 0);
    let outer4 = fields.iter().rfind(|f| f.num == 4 && f.kind == 'm')?;
    let dir_block = outer4
        .children
        .iter()
        .rfind(|f| f.num == 4 && f.kind == 'm')
        .unwrap_or(outer4);
    let stops: Vec<DirStopData> = dir_block
        .children
        .iter()
        .filter(|f| f.num == 1 && f.kind == 'm')
        .map(parse_dir_stop)
        .collect();
    let travel_mode = dir_block
        .children
        .iter()
        .find(|f| f.num == 3 && f.kind == 'e')
        .and_then(|f| match f.val {
            "0" => Some(TravelMode::Driving),
            "1" => Some(TravelMode::Cycling),
            "2" => Some(TravelMode::Walking),
            "3" => Some(TravelMode::Transit),
            _ => None,
        });
    if stops.is_empty() && travel_mode.is_none() {
        return None;
    }
    Some(DirData { stops, travel_mode })
}

fn parse_stop_with_data(text: &str, data: Option<&DirStopData>) -> Option<RouteStop> {
    let mut stop = parse_stop_text(text)?;
    if stop.point.is_none()
        && let Some(point) = data.and_then(|d| d.point)
    {
        stop.point = Some(point);
        if stop.name.is_none() {
            stop.name = stop.query.take();
        }
    }
    Some(stop)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::parse;

    #[test]
    fn hosts() {
        for host in [
            "google.com",
            "www.google.com",
            "maps.google.com",
            "www.google.de",
            "www.google.co.uk",
            "www.google.com.tr",
            "maps.google.co.in",
        ] {
            assert!(is_google_host(host), "{host}");
        }
        for host in [
            "google",
            "notgoogle.com",
            "google.evil.example.com",
            "www.google.c",
            "google.com.attacker",
        ] {
            assert!(!is_google_host(host), "{host}");
        }
    }

    #[test]
    fn feature_ids() {
        assert_eq!(
            feature_cid("0x479e7415349b0571:0xb7e03dcf1f6347f6").as_deref(),
            Some("13249658063518124022")
        );
        assert_eq!(feature_cid("0x0:0x0"), None);
        assert_eq!(feature_cid("junk"), None);
    }

    #[test]
    fn short_links() {
        let link = parse("https://maps.app.goo.gl/AbCdEf123").unwrap();
        assert!(link.needs_redirect);
        assert_eq!(link.point, None);
        assert!(parse("https://goo.gl/maps/Cji0V").unwrap().needs_redirect);
        assert_eq!(parse("https://goo.gl/abc"), None);
        assert_eq!(parse("https://maps.app.goo.gl/"), None);
    }

    #[test]
    fn multi_stop_directions() {
        let link = parse(
            "https://www.google.com/maps/dir/?api=1&origin=47.3769,8.5417&waypoints=47.3748,8.5435%7C47.3722,8.5446&destination=47.3702,8.5486&travelmode=bicycling",
        )
        .unwrap();
        assert_eq!(
            link.origin.as_ref().and_then(|s| s.point),
            Point::new(47.3769, 8.5417)
        );
        assert_eq!(
            link.waypoints
                .iter()
                .filter_map(|s| s.point)
                .collect::<Vec<_>>(),
            vec![
                Point::new(47.3748, 8.5435).unwrap(),
                Point::new(47.3722, 8.5446).unwrap(),
            ]
        );
        assert_eq!(link.point, Point::new(47.3702, 8.5486));
        assert_eq!(link.travel_mode, Some(TravelMode::Cycling));

        // No origin: Current Location omitted.
        let from_here = parse(
            "https://www.google.com/maps/dir/?api=1&origin=Current+Location&waypoints=Bellevue|Central&destination=47.37,8.54&travelmode=walking",
        )
        .unwrap();
        assert_eq!(from_here.origin, None);
        assert_eq!(
            from_here
                .waypoints
                .iter()
                .filter_map(|s| s.query.as_deref())
                .collect::<Vec<_>>(),
            vec!["Bellevue", "Central"]
        );
        assert_eq!(from_here.travel_mode, Some(TravelMode::Walking));

        // /maps/dir/<start>/<stop1>/<stop2>/<dest>
        let path_dir = parse(
            "https://www.google.com/maps/dir/47.3769,8.5417/47.3748,8.5435/47.3702,8.5486/@47.373,8.545,14z",
        )
        .unwrap();
        assert_eq!(
            path_dir.origin.as_ref().and_then(|s| s.point),
            Point::new(47.3769, 8.5417)
        );
        assert_eq!(
            path_dir
                .waypoints
                .iter()
                .filter_map(|s| s.point)
                .collect::<Vec<_>>(),
            vec![Point::new(47.3748, 8.5435).unwrap()]
        );
        assert_eq!(path_dir.point, Point::new(47.3702, 8.5486));

        // Legacy daddr with +to:
        let legacy = parse(
            "https://maps.google.com/?saddr=47.3769,8.5417&daddr=47.3748,8.5435+to:47.3702,8.5486",
        )
        .unwrap();
        assert_eq!(
            legacy.origin.as_ref().and_then(|s| s.point),
            Point::new(47.3769, 8.5417)
        );
        assert_eq!(
            legacy
                .waypoints
                .iter()
                .filter_map(|s| s.point)
                .collect::<Vec<_>>(),
            vec![Point::new(47.3748, 8.5435).unwrap()]
        );
        assert_eq!(legacy.point, Point::new(47.3702, 8.5486));

        // /maps/dir/A/B/C/@... without data=: viewport stays point_is_view, stops stay queries.
        let path_no_data = parse(
            "https://www.google.com/maps/dir/Z%C3%BCrich+HB/Kunsthaus/Bellevue/@47.373,8.545,14z",
        )
        .unwrap();
        assert_eq!(
            path_no_data
                .origin
                .as_ref()
                .and_then(|s| s.query.as_deref()),
            Some("Zürich HB")
        );
        assert_eq!(
            path_no_data
                .waypoints
                .first()
                .and_then(|s| s.query.as_deref()),
            Some("Kunsthaus")
        );
        assert_eq!(path_no_data.query.as_deref(), Some("Bellevue"));
        assert!(path_no_data.point_is_view);
        assert_eq!(path_no_data.point, Point::new(47.373, 8.545));

        // /maps/dir/A/B/C/@.../data= with per-stop coordinates, CIDs, and !3e travel mode.
        let path_with_data = parse(
            "https://www.google.com/maps/dir/Z%C3%BCrich+HB/Kunsthaus/Bellevue/@47.373,8.545,14z/data=!4m20!4m19!1m5!1m1!1s0x47900a00aa:0x111!2m2!1d8.540192!2d47.377847!1m5!1m1!1s0x47900a00bb:0x222!2m2!1d8.548155!2d47.370216!1m5!1m1!1s0x47900a00cc:0x333!2m2!1d8.545096!2d47.367093!3e2",
        )
        .unwrap();
        assert_eq!(
            path_with_data.origin.as_ref().and_then(|s| s.point),
            Point::new(47.377847, 8.540192)
        );
        assert_eq!(
            path_with_data
                .origin
                .as_ref()
                .and_then(|s| s.name.as_deref()),
            Some("Zürich HB")
        );
        assert_eq!(
            path_with_data.waypoints.first().and_then(|s| s.point),
            Point::new(47.370216, 8.548155)
        );
        assert_eq!(
            path_with_data
                .waypoints
                .first()
                .and_then(|s| s.name.as_deref()),
            Some("Kunsthaus")
        );
        assert!(!path_with_data.point_is_view);
        assert_eq!(path_with_data.point, Point::new(47.367093, 8.545096));
        assert_eq!(path_with_data.name.as_deref(), Some("Bellevue"));
        assert_eq!(path_with_data.query, None);
        assert_eq!(path_with_data.provider_id.as_deref(), Some("819"));
        assert_eq!(path_with_data.travel_mode, Some(TravelMode::Walking));

        // /maps/dir/A/B/C/@.../data= with CIDs only (no !2m2 coords) keeps viewport as view.
        let path_cid_no_coords = parse(
            "https://www.google.com/maps/dir/A/B/C/@47.373,8.545,14z/data=!4m11!4m10!1m2!1m1!1s0x1:0x2!1m2!1m1!1s0x1:0x3!1m2!1m1!1s0x1:0x4!3e1",
        )
        .unwrap();
        assert!(path_cid_no_coords.point_is_view);
        assert_eq!(path_cid_no_coords.name.as_deref(), Some("C"));
        assert_eq!(path_cid_no_coords.query, None);
        assert_eq!(path_cid_no_coords.provider_id.as_deref(), Some("4"));
        assert_eq!(path_cid_no_coords.travel_mode, Some(TravelMode::Cycling));

        // Destination without CID does not steal an earlier stop's CID.
        let dest_no_cid = parse(
            "https://www.google.com/maps/dir/A/B/C/@47.373,8.545,14z/data=!4m18!4m17!1m5!1m1!1s0x1:0x2!2m2!1d8.54!2d47.37!1m5!1m1!1s0x1:0x3!2m2!1d8.55!2d47.38!1m3!2m2!1d8.56!2d47.39!3e0",
        )
        .unwrap();
        assert_eq!(dest_no_cid.provider_id, None);
        assert_eq!(dest_no_cid.query.as_deref(), Some("C"));
        assert_eq!(dest_no_cid.point, Point::new(47.39, 8.56));
        assert_eq!(dest_no_cid.travel_mode, Some(TravelMode::Driving));

        // Trailing slash after data= still parses the final stop and !3e travel mode.
        let trailing_slash = parse(
            "https://www.google.com/maps/dir/A/B/C/@47.373,8.545,14z/data=!4m14!4m13!1m3!2m2!1d8.54!2d47.37!1m3!2m2!1d8.55!2d47.38!1m3!2m2!1d8.56!2d47.39!3e2/",
        )
        .unwrap();
        assert_eq!(trailing_slash.point, Point::new(47.39, 8.56));
        assert_eq!(trailing_slash.travel_mode, Some(TravelMode::Walking));
    }
}
