/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

//! Finds the circle in the bytes of a path whose fill is one whole circle, as the arcs of a canvas draw it.

use super::geometry::PathVerb;
use crate::geometry::FloatRect;

/// The rect around the circle that the fill of the path covers, if that is all that it covers.
///
/// The bytes are read in place, without an allocation, as a canvas asks for each of its fills.
pub fn circle_filled_by_serialized_path(bytes: &[u8]) -> Option<FloatRect> {
    const HEADER_SIZE: usize = 16;
    // NB: An arc turns by up to a third of a turn per conic, and a whole circumference is four quarter turns.
    const MOST_CONICS: usize = 4;
    const MOST_VERBS: usize = MOST_CONICS + 3;

    let read_u32 = |offset: usize| Some(u32::from_le_bytes(bytes.get(offset..offset + 4)?.try_into().ok()?));
    let read_f64 = |offset: usize| Some(f64::from(f32::from_bits(read_u32(offset)?)));
    let count_at = |offset: usize| Some(read_u32(offset)? as usize);
    let (verb_count, point_count, conic_count) = (count_at(4)?, count_at(8)?, count_at(12)?);
    if verb_count > MOST_VERBS || !(3..=MOST_CONICS).contains(&conic_count) {
        return None;
    }

    let is = |byte: &u8, verb: PathVerb| *byte == verb as u8;
    let (first, rest) = bytes.get(HEADER_SIZE..HEADER_SIZE + verb_count)?.split_first()?;
    let (conics, end) = rest.split_at_checked(conic_count)?;
    // NB: A fill closes the contour by itself, and closing it starts another one that covers nothing.
    let covers_nothing_else = match end {
        [] => true,
        [verb] => is(verb, PathVerb::Close) || is(verb, PathVerb::Move),
        [close, last] => is(close, PathVerb::Close) && is(last, PathVerb::Move),
        _ => false,
    };
    if !is(first, PathVerb::Move) || !conics.iter().all(|verb| is(verb, PathVerb::Conic)) || !covers_nothing_else {
        return None;
    }

    let points_start = HEADER_SIZE + verb_count.div_ceil(4) * 4;
    let weights_start = points_start + point_count * 8;
    let point_at = |index: usize| {
        Some((
            read_f64(points_start + index * 8)?,
            read_f64(points_start + index * 8 + 4)?,
        ))
    };
    let weight_at = |index: usize| read_f64(weights_start + index * 4);
    if point_count < 1 + conic_count * 2 {
        return None;
    }

    // The center of the circle that a conic is an arc of. The conic from a to b with the control point c is one if c
    // is where the tangents at a and b meet, and the weight is the cosine of half the angle that it turns by. The
    // center is then on the line from c through the middle of a and b.
    let center_for = |index: usize| {
        let (a, c, b) = (point_at(index * 2)?, point_at(index * 2 + 1)?, point_at(index * 2 + 2)?);
        let weight = weight_at(index)?;
        let ratio = weight * weight / (1.0 - weight * weight);
        let middle = ((a.0 + b.0) / 2.0, (a.1 + b.1) / 2.0);
        Some((middle.0 + (middle.0 - c.0) * ratio, middle.1 + (middle.1 - c.1) * ratio))
    };
    let distance = |a: (f64, f64), b: (f64, f64)| ((a.0 - b.0).powi(2) + (a.1 - b.1).powi(2)).sqrt();

    let start = point_at(0)?;
    let center = center_for(0)?;
    let radius = distance(start, center);
    // The points are floats, so they are on the circle but for what rounding to one can move them by.
    let tolerance = f64::from(f32::EPSILON) * 16.0 * (center.0.abs() + center.1.abs() + radius);
    // NB: A comparison with NaN is false, so these are written for that to mean that it is no circle.
    if !(radius > tolerance * 16.0) {
        return None;
    }

    let mut direction = 0.0;
    for index in 0..conic_count {
        let weight = weight_at(index)?;
        // Each conic turns by between about a quarter and a third of a turn, so that a contour that ends where it
        // starts has gone around the center one time.
        if !(weight > 0.499 && weight < 0.75) {
            return None;
        }
        let (a, b) = (point_at(index * 2)?, point_at(index * 2 + 2)?);
        let is_on_circle =
            distance(center_for(index)?, center) <= tolerance && (distance(b, center) - radius).abs() <= tolerance;
        let turn = (a.0 - center.0) * (b.1 - center.1) - (a.1 - center.1) * (b.0 - center.0);
        if !is_on_circle || !(turn * direction >= 0.0) || turn == 0.0 {
            return None;
        }
        direction = turn;
    }

    // NB: Scripts also draw circles as arcs to 6.28 or 6.283. The fill of one lacks the sliver between the arc that is
    //     left out and the line that closes the contour. That is less than a hundredth of a pixel wide at a radius of
    //     5000 pixels where the gap is as below.
    if !(distance(start, point_at(conic_count * 2)?) <= radius / 256.0) {
        return None;
    }

    // NB: Skia draws an oval as a circle only if the floats of its edges are exactly as far apart in x as in y. So the
    //     edges are moved to multiples of the largest step between two floats of their size, whose differences are exact.
    #[allow(clippy::cast_possible_truncation, reason = "only its size matters")]
    let farther_than_edges = (center.0.abs() + center.1.abs() + radius) as f32;
    let power_of_two = f32::from_bits(farther_than_edges.to_bits() & f32::INFINITY.to_bits());
    let step = f64::from(power_of_two * f32::EPSILON);
    #[allow(clippy::cast_possible_truncation, reason = "a multiple of the step is a float")]
    let rounded = |value: f64| ((value / step).round() * step) as f32;
    let diameter = rounded(radius * 2.0);
    Some(FloatRect::new(
        rounded(center.0 - radius),
        rounded(center.1 - radius),
        diameter,
        diameter,
    ))
}

#[cfg(test)]
mod tests {
    use super::circle_filled_by_serialized_path;
    use crate::geometry::FloatPoint;
    use crate::path::Path;
    use std::f64::consts::TAU;

    fn point_at_angle(center: (f32, f32), radii: (f32, f32), angle: f64) -> FloatPoint {
        #[allow(clippy::cast_possible_truncation, reason = "the points of paths are floats")]
        FloatPoint {
            x: center.0 + radii.0 * angle.cos() as f32,
            y: center.1 + radii.1 * angle.sin() as f32,
        }
    }

    /// Turns by each of the sweeps, with conics that turn by up to a third of a turn each, as the arcs of paths do.
    fn arc(center: (f32, f32), radii: (f32, f32), start: f64, sweeps: &[f64]) -> Path {
        let mut path = Path::new();
        path.move_to(point_at_angle(center, radii, start));
        let mut angle = start;
        for sweep in sweeps {
            let conic_count = (sweep.abs() / (TAU / 3.0) - 1e-9).ceil();
            let turn = sweep / conic_count;
            let weight = (turn / 2.0).cos();
            #[allow(
                clippy::cast_possible_truncation,
                reason = "the points and weights of paths are floats"
            )]
            let (control_radii, weight) = (
                (
                    (f64::from(radii.0) / weight) as f32,
                    (f64::from(radii.1) / weight) as f32,
                ),
                weight as f32,
            );
            #[allow(clippy::cast_possible_truncation, clippy::cast_sign_loss, reason = "a few conics")]
            for _ in 0..conic_count as usize {
                let control = point_at_angle(center, control_radii, angle + turn / 2.0);
                angle += turn;
                path.conic_to(control, point_at_angle(center, radii, angle), weight);
            }
        }
        path
    }

    fn circle_of(path: &Path) -> Option<[f32; 4]> {
        circle_filled_by_serialized_path(&path.serialize_to_bytes())
            .map(|rect| [rect.x, rect.y, rect.width, rect.height])
    }

    #[test]
    fn whole_circles_are_found() {
        for (center, radius) in [
            ((0.0, 0.0), 1.0),
            ((100.5, 200.25), 21.0),
            ((1079.3, 2009.7), 1.5),
            ((-300.0, 5000.0), 4000.0),
        ] {
            for start in [0.0, 1.0, -2.5] {
                for sweeps in [&[TAU / 2.0; 2][..], &[-TAU / 2.0; 2], &[6.283], &[6.28], &[-6.283]] {
                    let mut path = arc(center, (radius, radius), start, sweeps);
                    for _ in 0..2 {
                        let circle = circle_of(&path).expect("the path is a circle");
                        let expected = [center.0 - radius, center.1 - radius, radius * 2.0, radius * 2.0];
                        for (actual, expected) in circle.into_iter().zip(expected) {
                            assert!((actual - expected).abs() < 0.005, "{actual} is not {expected}");
                        }
                        let [x, y, width, height] = circle;
                        assert_eq!((x + width) - x, (y + height) - y);
                        path.close();
                    }
                }
            }
        }
    }

    #[test]
    fn other_paths_are_no_circles() {
        let center = (100.0, 200.0);
        let round = (20.0, 20.0);
        assert_eq!(circle_of(&Path::new()), None);
        // Arcs that leave out a part that can be seen.
        assert_eq!(circle_of(&arc(center, round, 0.0, &[6.2])), None);
        assert_eq!(circle_of(&arc(center, round, 0.0, &[TAU * 0.75])), None);
        assert_eq!(circle_of(&arc(center, round, 0.0, &[TAU / 2.0])), None);
        // Arcs that go back to where they started.
        assert_eq!(circle_of(&arc(center, round, 0.0, &[TAU / 2.0, -TAU / 2.0])), None);
        // Ellipses.
        assert_eq!(circle_of(&arc(center, (20.0, 21.0), 0.0, &[TAU / 2.0; 2])), None);
        // More than one contour.
        let mut path = arc(center, round, 0.0, &[TAU / 2.0; 2]);
        path.append_path(&arc(center, (10.0, 10.0), 0.0, &[TAU / 2.0; 2]));
        assert_eq!(circle_of(&path), None);
        // A line to the start of the arc.
        let mut path = Path::new();
        path.move_to(FloatPoint { x: 0.0, y: 0.0 });
        path.line_to(point_at_angle(center, round, 0.0));
        path.append_path(&arc(center, round, 0.0, &[TAU / 2.0; 2]));
        assert_eq!(circle_of(&path), None);
        // Bytes that end too early.
        let bytes = arc(center, round, 0.0, &[TAU / 2.0; 2]).serialize_to_bytes();
        for length in 0..bytes.len() {
            assert!(circle_filled_by_serialized_path(&bytes[..length]).is_none());
        }
    }
}
