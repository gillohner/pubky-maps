//! Google Encoded Polyline (5 decimals) encoding, decoding and validation for `route.line`.

use std::fmt::Write;

const SCALE: f64 = 100_000.0;
const MIN_LAT_E5: i64 = -9_000_000;
const MAX_LAT_E5: i64 = 9_000_000;
const MIN_LON_E5: i64 = -18_000_000;
const MAX_LON_E5: i64 = 18_000_000;

fn scale_coord(value: f64, max_degrees: f64) -> Result<i64, String> {
    if !value.is_finite() || value.abs() > max_degrees {
        return Err("Validation Error: route polyline coordinate out of range".into());
    }
    // Round half-up cleanly without overflow: values are within [-180, 180].
    let scaled = (value * SCALE + 0.5).floor() as i64;
    let bound = (max_degrees * SCALE) as i64;
    Ok(scaled.clamp(-bound, bound))
}

fn encode_signed_delta(delta: i64, out: &mut String) {
    let shifted = if delta < 0 { !(delta << 1) } else { delta << 1 } as u64;
    let mut v = shifted;
    while v >= 0x20 {
        let ch = char::from(((0x20 | (v & 0x1f)) + 63) as u8);
        let _ = out.write_char(ch);
        v >>= 5;
    }
    let ch = char::from((v + 63) as u8);
    let _ = out.write_char(ch);
}

/// Encodes `(lat, lon)` pairs as a 5-decimal Google Encoded Polyline.
pub fn encode_polyline5(points: &[(f64, f64)]) -> Result<String, String> {
    if points.len() < 2 {
        return Err("Validation Error: route line must have at least 2 points".into());
    }
    let mut out = String::new();
    let mut prev_lat = 0i64;
    let mut prev_lon = 0i64;
    for &(lat, lon) in points {
        let lat_e5 = scale_coord(lat, 90.0)?;
        let lon_e5 = scale_coord(lon, 180.0)?;
        encode_signed_delta(lat_e5 - prev_lat, &mut out);
        encode_signed_delta(lon_e5 - prev_lon, &mut out);
        prev_lat = lat_e5;
        prev_lon = lon_e5;
    }
    Ok(out)
}

/// Decodes a 5-decimal Google Encoded Polyline into `(lat, lon)` pairs.
pub fn decode_polyline5(line: &str) -> Result<Vec<(f64, f64)>, String> {
    if line.is_empty() {
        return Err("Validation Error: route line must not be empty".into());
    }
    let bytes = line.as_bytes();
    let mut index = 0;
    let mut lat = 0i64;
    let mut lon = 0i64;
    let mut points = Vec::new();

    while index < bytes.len() {
        let d_lat = decode_delta(bytes, &mut index)?;
        if index >= bytes.len() {
            return Err("Validation Error: route line has an incomplete coordinate pair".into());
        }
        let d_lon = decode_delta(bytes, &mut index)?;
        lat = lat
            .checked_add(d_lat)
            .ok_or_else(|| "Validation Error: route line latitude overflow".to_string())?;
        lon = lon
            .checked_add(d_lon)
            .ok_or_else(|| "Validation Error: route line longitude overflow".to_string())?;
        if !(MIN_LAT_E5..=MAX_LAT_E5).contains(&lat) || !(MIN_LON_E5..=MAX_LON_E5).contains(&lon) {
            return Err("Validation Error: route line coordinate out of Earth bounds".into());
        }
        points.push((lat as f64 / SCALE, lon as f64 / SCALE));
    }

    if points.len() < 2 {
        return Err("Validation Error: route line must have at least 2 points".into());
    }
    Ok(points)
}

fn decode_delta(bytes: &[u8], index: &mut usize) -> Result<i64, String> {
    let mut result: u64 = 0;
    let mut shift: u32 = 0;
    loop {
        let Some(&b) = bytes.get(*index) else {
            return Err("Validation Error: route line ended mid-coordinate".into());
        };
        *index += 1;
        if !(63..=126).contains(&b) {
            return Err(
                "Validation Error: route line must be a valid 5-decimal encoded polyline".into(),
            );
        }
        if shift >= 60 {
            return Err("Validation Error: route line coordinate encoding is too long".into());
        }
        let chunk = (b - 63) as u64;
        result |= (chunk & 0x1f) << shift;
        shift += 5;
        if chunk < 0x20 {
            break;
        }
    }
    let delta = if (result & 1) != 0 {
        !(result >> 1) as i64
    } else {
        (result >> 1) as i64
    };
    Ok(delta)
}

/// Checks that `field` holds a valid 5-decimal encoded polyline of at least 2 points.
pub(crate) fn validate_polyline5(field: &str, line: &str) -> Result<(), String> {
    decode_polyline5(line).map(|_| ()).map_err(|e| {
        if let Some(rest) = e.strip_prefix("Validation Error: route line ") {
            format!("Validation Error: {field} {rest}")
        } else {
            e
        }
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trips_example_polyline() {
        let encoded = "_p~iF~ps|U_ulLnnqC_mqNvxq`@";
        let pts = decode_polyline5(encoded).unwrap();
        assert_eq!(
            pts,
            vec![(38.5, -120.2), (40.7, -120.95), (43.252, -126.453)]
        );
        assert_eq!(encode_polyline5(&pts).unwrap(), encoded);
    }

    #[test]
    fn rejects_malformed_polylines() {
        assert!(decode_polyline5("").is_err());
        assert!(decode_polyline5("_p~iF~ps|U").is_err()); // 1 point only
        assert!(decode_polyline5("_p~iF").is_err()); // odd coordinate
        assert!(decode_polyline5("~~~").is_err()); // truncated varint
        assert!(decode_polyline5("abc!def").is_err()); // out-of-range ASCII
    }
}
