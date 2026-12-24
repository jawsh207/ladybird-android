/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

//! The momentum of a finger's flick on Android, which moves like the flings of Android's own views.

// The app has Android work out how far a flick goes and for how long. Only its steps are made here, in time with the
// frames that show them: steps from the app would cross two processes on their way, and miss a frame now and then.

use ak::time::{Duration, MonotonicTime};
use libgfx_rust::FloatPoint;

// The control points of the curve that android.widget.Scroller flings by, for the time and for the distance.
const TIME_CONTROL_POINTS: (f64, f64) = (0.175, 0.35);
const DISTANCE_CONTROL_POINTS: (f64, f64) = (0.5, 1.0);

/// Displacements are in wheel delta units.
pub struct AndroidFling {
    displacement: FloatPoint,
    duration_in_seconds: f64,
    started_at: MonotonicTime,
    distance_share_at_last_step: f64,
    finished: bool,
}

fn cubic(parameter: f64, control_points: (f64, f64)) -> f64 {
    let rest = 1.0 - parameter;
    3.0 * parameter * rest * (rest * control_points.0 + parameter * control_points.1)
        + parameter * parameter * parameter
}

/// The share of the distance that a fling has covered after the given share of its duration.
fn distance_share_at(time_share: f64) -> f64 {
    if time_share <= 0.0 {
        return 0.0;
    }
    if time_share >= 1.0 {
        return 1.0;
    }
    let (mut low, mut high) = (0.0, 1.0);
    for _ in 0..30 {
        let middle = (low + high) / 2.0;
        if cubic(middle, TIME_CONTROL_POINTS) < time_share {
            low = middle;
        } else {
            high = middle;
        }
    }
    cubic((low + high) / 2.0, DISTANCE_CONTROL_POINTS)
}

impl AndroidFling {
    pub fn start(displacement: FloatPoint, duration: Duration, now: MonotonicTime) -> Option<Self> {
        let duration_in_seconds = duration.to_seconds_f64();
        if duration_in_seconds <= 0.0 || displacement.is_zero() {
            return None;
        }
        Some(Self {
            displacement,
            duration_in_seconds,
            started_at: now,
            distance_share_at_last_step: 0.0,
            finished: false,
        })
    }

    fn time_share_at(&self, time: MonotonicTime) -> f64 {
        (time - self.started_at).to_seconds_f64() / self.duration_in_seconds
    }

    /// In wheel delta units per second.
    pub fn velocity_at(&self, time: MonotonicTime) -> FloatPoint {
        const INTERVAL_IN_SECONDS: f64 = 0.001;
        let time_share = self.time_share_at(time);
        let later_time_share = time_share + INTERVAL_IN_SECONDS / self.duration_in_seconds;
        let covered_share = distance_share_at(later_time_share) - distance_share_at(time_share);
        self.displacement.scaled((covered_share / INTERVAL_IN_SECONDS) as f32)
    }

    /// Returns the displacement since the previous step, or no value after the fling stops.
    pub fn step(&mut self, now: MonotonicTime) -> Option<FloatPoint> {
        if self.finished {
            return None;
        }
        let time_share = self.time_share_at(now);
        self.finished = time_share >= 1.0;
        let distance_share = distance_share_at(time_share);
        // A frame can have started before the finger lifted.
        if distance_share <= self.distance_share_at_last_step {
            return Some(FloatPoint::default());
        }
        let step = self
            .displacement
            .scaled((distance_share - self.distance_share_at_last_step) as f32);
        self.distance_share_at_last_step = distance_share;
        Some(step)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(milliseconds: i64) -> MonotonicTime {
        MonotonicTime::from_nanoseconds(1_000_000_000 + milliseconds * 1_000_000)
    }

    fn fling() -> AndroidFling {
        AndroidFling::start(
            FloatPoint { x: 0.0, y: 1000.0 },
            Duration::from_milliseconds(800),
            at(0),
        )
        .unwrap()
    }

    #[test]
    fn covers_the_whole_distance_in_the_given_time() {
        let mut fling = fling();
        let mut distance = 0.0;
        let mut time = 0;
        while let Some(step) = fling.step(at(time)) {
            distance += step.y;
            time += 11;
        }
        assert!((distance - 1000.0).abs() < 0.1, "{distance}");
        assert!((800..=822).contains(&time), "{time}");
    }

    #[test]
    fn slows_down_all_the_way() {
        let mut fling = fling();
        let mut previous = f32::MAX;
        for frame in 1..80 {
            let step = fling.step(at(frame * 10)).unwrap().y;
            assert!(
                step > 0.0 && step < previous + 0.01,
                "frame {frame}: {step} after {previous}"
            );
            previous = step;
        }
    }

    #[test]
    fn late_frames_change_nothing_about_where_it_is() {
        let (mut steady, mut late) = (fling(), fling());
        let steady_distance: f32 = (1..=40).map(|frame| steady.step(at(frame * 10)).unwrap().y).sum();
        let late_distance: f32 = [30, 70, 390, 400]
            .map(|time| late.step(at(time)).unwrap().y)
            .iter()
            .sum();
        assert!((steady_distance - late_distance).abs() < 0.1);
    }

    #[test]
    fn follows_the_control_points() {
        // Halfway along the curve, by hand.
        let time_share = 0.375 * (0.175 + 0.35) + 0.125;
        let distance_share = 0.375 * (0.5 + 1.0) + 0.125;
        assert!((distance_share_at(time_share) - distance_share).abs() < 1e-6);
        assert_eq!(distance_share_at(0.0), 0.0);
        assert_eq!(distance_share_at(1.0), 1.0);
    }

    #[test]
    fn frame_from_before_the_lift_and_empty_flings() {
        assert!(fling().step(at(-5)).unwrap().is_zero());
        assert!(AndroidFling::start(FloatPoint::default(), Duration::from_milliseconds(800), at(0)).is_none());
        assert!(AndroidFling::start(FloatPoint { x: 1.0, y: 0.0 }, Duration::from_milliseconds(0), at(0)).is_none());
    }
}
