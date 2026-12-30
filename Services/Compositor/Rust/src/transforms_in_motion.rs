/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

//! Which transforms of a context are in motion: those the page keeps changing, as a script that animates an element
//! through its style does. Layers are planned with these as nodes that move on their own, so that what they move is
//! rastered once instead of with the page around it at every step.

use ak::time::{Duration, MonotonicTime};
use libcompositing_rust::display_list::animated_transform_spaces::MAXIMUM_COUNT_OF_TRANSFORMS_IN_MOTION;
use libcompositing_rust::display_list::commands::SpatialNodeIndex;
use libcompositing_rust::visual_context::{SpatialData, VisualContextTree};
use std::collections::{BTreeMap, VecDeque};

pub const TIME_BETWEEN_CHECKS_OF_TRANSFORMS_IN_MOTION: Duration = Duration::from_milliseconds(500);

/// A transform that is changed once, or a few times in response to input, is not worth a layer.
const COUNT_OF_CHANGES_OF_STEADY_MOTION: usize = 4;
const LONGEST_TIME_THOSE_CHANGES_TAKE: Duration = Duration::from_milliseconds(250);
const LONGEST_TIME_BETWEEN_TWO_OF_THEM: Duration = Duration::from_milliseconds(100);

/// Layers are planned anew, and tiles rastered anew, both as a transform comes into motion and as it comes to rest, so
/// one that comes back into motion soon is kept for twice as long after its next change.
const SHORTEST_TIME_KEPT_AT_REST: Duration = Duration::from_milliseconds(1_000);
const LONGEST_TIME_KEPT_AT_REST: Duration = Duration::from_milliseconds(8_000);
const TIME_REMEMBERED_AFTER_COMING_TO_REST: Duration = Duration::from_milliseconds(10_000);

const SHORTEST_TIME_BETWEEN_CHOICES: Duration = Duration::from_milliseconds(250);

/// How many transforms may show something for them to get layers again after more showed than fit, so that a page that
/// moves about as many as fit doesn't have its layers planned anew all the time.
const COUNT_THAT_FITS_AGAIN: usize = MAXIMUM_COUNT_OF_TRANSFORMS_IN_MOTION * 3 / 4;

/// What to do while more transforms in motion show something than can have layers, or while layers would save less than
/// they take.
#[derive(Clone, Copy, PartialEq, Eq)]
enum WhenTooManyShow {
    GiveLayersToLargest,
    GiveNoLayers,
}

impl WhenTooManyShow {
    /// What has no layer is rastered with the page around it at every step all the same, and shows between those that
    /// have one, in layers of its own. A phone's GPU takes longer to composite all of these than layers save.
    const ON_THIS_PLATFORM: Self = if cfg!(target_os = "android") {
        Self::GiveNoLayers
    } else {
        Self::GiveLayersToLargest
    };
}

/// Notes a change at `now`, and answers whether the latest changes make up steady motion.
fn note_change(times_of_latest_changes: &mut VecDeque<MonotonicTime>, now: MonotonicTime) -> bool {
    if times_of_latest_changes
        .back()
        .is_some_and(|&latest_change| now - latest_change > LONGEST_TIME_BETWEEN_TWO_OF_THEM)
    {
        times_of_latest_changes.clear();
    }
    times_of_latest_changes.push_back(now);
    if times_of_latest_changes.len() > COUNT_OF_CHANGES_OF_STEADY_MOTION {
        times_of_latest_changes.pop_front();
    }
    times_of_latest_changes.len() == COUNT_OF_CHANGES_OF_STEADY_MOTION
        && now - times_of_latest_changes[0] <= LONGEST_TIME_THOSE_CHANGES_TAKE
}

struct ChangingTransform {
    times_of_latest_changes: VecDeque<MonotonicTime>,
    keeps_changing: bool,
    times_of_latest_changes_of_content: VecDeque<MonotonicTime>,
    content_keeps_changing: bool,
    /// The share of the content that each of its latest changes lay in, up to as many as make up steady motion.
    shares_of_content_latest_changes_lay_in: VecDeque<f32>,
    time_kept_at_rest: Duration,
    came_to_rest_at: Option<MonotonicTime>,
}

impl ChangingTransform {
    fn changed_at(now: MonotonicTime) -> Self {
        Self {
            times_of_latest_changes: VecDeque::from([now]),
            keeps_changing: false,
            times_of_latest_changes_of_content: VecDeque::new(),
            content_keeps_changing: false,
            shares_of_content_latest_changes_lay_in: VecDeque::new(),
            time_kept_at_rest: SHORTEST_TIME_KEPT_AT_REST,
            came_to_rest_at: None,
        }
    }

    fn latest_change(&self) -> MonotonicTime {
        *self.times_of_latest_changes.back().expect("a transform that changed")
    }

    fn change(&mut self, now: MonotonicTime) {
        let is_steady = note_change(&mut self.times_of_latest_changes, now);
        if self.keeps_changing || !is_steady {
            return;
        }
        self.keeps_changing = true;
        if self.came_to_rest_at.take().is_some() {
            self.time_kept_at_rest = (self.time_kept_at_rest + self.time_kept_at_rest).min(LONGEST_TIME_KEPT_AT_REST);
        }
    }

    fn change_content(&mut self, share: f32, now: MonotonicTime) {
        self.content_keeps_changing |= note_change(&mut self.times_of_latest_changes_of_content, now);
        self.shares_of_content_latest_changes_lay_in.push_back(share);
        if self.shares_of_content_latest_changes_lay_in.len() > COUNT_OF_CHANGES_OF_STEADY_MOTION {
            self.shares_of_content_latest_changes_lay_in.pop_front();
        }
    }

    /// The share of the content that keeps changing. A change of more than that now and then does not count, as a layer
    /// is worth having between two of them.
    fn share_of_content_that_keeps_changing_at(&self, now: MonotonicTime) -> f32 {
        let content_keeps_changing = self.content_keeps_changing
            && self
                .times_of_latest_changes_of_content
                .back()
                .is_some_and(|&latest_change| now - latest_change < SHORTEST_TIME_KEPT_AT_REST);
        if !content_keeps_changing {
            return 0.0;
        }
        self.shares_of_content_latest_changes_lay_in
            .iter()
            .copied()
            .fold(1.0, f32::min)
    }

    /// Answers whether the transform came to rest.
    fn check(&mut self, now: MonotonicTime) -> bool {
        if !self.keeps_changing || now - self.latest_change() < self.time_kept_at_rest {
            return false;
        }
        self.keeps_changing = false;
        self.came_to_rest_at = Some(now);
        true
    }

    fn is_remembered_at(&self, now: MonotonicTime) -> bool {
        self.keeps_changing
            || now - self.came_to_rest_at.unwrap_or(self.latest_change()) < TIME_REMEMBERED_AFTER_COMING_TO_REST
    }
}

#[derive(Default)]
pub struct TransformsInMotion {
    changing_transforms: BTreeMap<SpatialNodeIndex, ChangingTransform>,
    /// In the order of their indices.
    nodes_in_motion: Vec<SpatialNodeIndex>,
    too_many_show: bool,
    changing_content_covers_too_much: bool,
    latest_choice: Option<MonotonicTime>,
    latest_note: MonotonicTime,
}

impl TransformsInMotion {
    pub fn some_transform_keeps_changing(&self) -> bool {
        self.changing_transforms
            .values()
            .any(|transform| transform.keeps_changing)
    }

    /// Notes which transforms the tree the page published at `now` changed.
    pub fn tree_was_published(&mut self, previous: &VisualContextTree, tree: &VisualContextTree, now: MonotonicTime) {
        self.latest_note = now;
        self.changing_transforms.retain(|node, transform| {
            let index = node.0 as usize;
            let is_same_transform = match (previous.spatial_nodes.get(index), tree.spatial_nodes.get(index)) {
                (Some(before), Some(after)) => {
                    before.parent == after.parent && matches!(after.data, SpatialData::Transform(_))
                }
                _ => false,
            };
            is_same_transform && transform.is_remembered_at(now)
        });
        for (index, (before, after)) in previous.spatial_nodes.iter().zip(&tree.spatial_nodes).enumerate() {
            let (SpatialData::Transform(transform_before), SpatialData::Transform(transform)) =
                (&before.data, &after.data)
            else {
                continue;
            };
            if before.parent != after.parent
                || (transform_before.position == transform.position
                    && transform_before.matrix == transform.matrix
                    && transform_before.origin == transform.origin)
            {
                continue;
            }
            self.transform_changed(SpatialNodeIndex(index as u32), now);
        }
    }

    fn transform_changed(&mut self, node: SpatialNodeIndex, now: MonotonicTime) {
        match self.changing_transforms.get_mut(&node) {
            Some(transform) => transform.change(now),
            None => {
                self.changing_transforms
                    .insert(node, ChangingTransform::changed_at(now));
            }
        }
    }

    /// The transforms whose content is worth comparing with what it was, for `content_changed()`. There are none where
    /// layers don't depend on it.
    pub fn transforms_to_compare_content_of(&self) -> Vec<SpatialNodeIndex> {
        if WhenTooManyShow::ON_THIS_PLATFORM != WhenTooManyShow::GiveNoLayers {
            return Vec::new();
        }
        self.transforms_that_keep_changing()
    }

    fn transforms_that_keep_changing(&self) -> Vec<SpatialNodeIndex> {
        self.changing_transforms
            .iter()
            .filter(|(_, transform)| transform.keeps_changing)
            .map(|(&node, _)| node)
            .collect()
    }

    /// Notes that the page published other content for the transforms at `now`, each with the share of its content that
    /// what changed lies in.
    pub fn content_changed(&mut self, nodes_with_changed_shares: &[(SpatialNodeIndex, f32)], now: MonotonicTime) {
        for &(node, share) in nodes_with_changed_shares {
            if let Some(transform) = self.changing_transforms.get_mut(&node) {
                transform.change_content(share, now);
            }
        }
    }

    /// Answers whether some transform came to rest, which a frame is to show rastered with the page around it.
    pub fn check(&mut self, now: MonotonicTime) -> bool {
        self.latest_note = now;
        let mut some_transform_came_to_rest = false;
        for transform in self.changing_transforms.values_mut() {
            some_transform_came_to_rest |= transform.check(now);
        }
        some_transform_came_to_rest
    }

    /// The transforms to choose those in motion among, unless the latest choice holds: it is made anew now and then, as
    /// others come into motion or scroll into view, and once every transform came to rest.
    pub fn transforms_to_choose_among(&mut self) -> Option<Vec<SpatialNodeIndex>> {
        let now = self.latest_note;
        if self.some_transform_keeps_changing() {
            let was_chosen_just_now = self
                .latest_choice
                .is_some_and(|latest_choice| now - latest_choice < SHORTEST_TIME_BETWEEN_CHOICES);
            if was_chosen_just_now {
                return None;
            }
        } else if self.nodes_in_motion.is_empty() {
            self.too_many_show = false;
            self.changing_content_covers_too_much = false;
            return None;
        }
        self.latest_choice = Some(now);
        Some(self.transforms_that_keep_changing())
    }

    /// Chooses among the transforms that can have layers, each with the area of the viewport it shows something in.
    /// Those in motion already stay so while they keep changing and what else shows fits beside them.
    pub fn choose(
        &mut self,
        transforms_with_visible_areas: &[(SpatialNodeIndex, i64)],
        viewport_area: i64,
    ) -> &[SpatialNodeIndex] {
        self.choose_with(
            transforms_with_visible_areas,
            viewport_area,
            WhenTooManyShow::ON_THIS_PLATFORM,
        )
    }

    fn choose_with(
        &mut self,
        transforms_with_visible_areas: &[(SpatialNodeIndex, i64)],
        viewport_area: i64,
        when_too_many_show: WhenTooManyShow,
    ) -> &[SpatialNodeIndex] {
        let mut visible: Vec<(SpatialNodeIndex, i64)> = transforms_with_visible_areas
            .iter()
            .copied()
            .filter(|&(_, area)| area > 0)
            .collect();
        let count_that_fits = if self.too_many_show {
            COUNT_THAT_FITS_AGAIN
        } else {
            MAXIMUM_COUNT_OF_TRANSFORMS_IN_MOTION
        };
        self.too_many_show = visible.len() > count_that_fits;
        // What keeps changing in a layer is rastered at every step all the same. There, the layer only saves rastering the
        // page around it, which takes at most the area of the viewport, and is composited on top. So layers are not worth
        // it once what keeps changing in them covers more than the viewport together, as where they overlap.
        let area_of_changing_content: i64 = visible
            .iter()
            .map(|(node, area)| {
                let share = self.changing_transforms.get(node).map_or(0.0, |transform| {
                    transform.share_of_content_that_keeps_changing_at(self.latest_note)
                });
                (*area as f64 * f64::from(share)) as i64
            })
            .sum();
        let area_worth_layers = if self.changing_content_covers_too_much {
            viewport_area / 4 * 3
        } else {
            viewport_area
        };
        self.changing_content_covers_too_much = area_of_changing_content > area_worth_layers;
        if (self.too_many_show || self.changing_content_covers_too_much)
            && when_too_many_show == WhenTooManyShow::GiveNoLayers
        {
            self.nodes_in_motion.clear();
            return &self.nodes_in_motion;
        }
        visible.sort_by_key(|&(node, area)| (std::cmp::Reverse(area), node));
        visible.truncate(MAXIMUM_COUNT_OF_TRANSFORMS_IN_MOTION);
        self.nodes_in_motion.retain(|node| {
            transforms_with_visible_areas
                .iter()
                .any(|(can_have_layer, _)| can_have_layer == node)
        });
        let some_visible_transform_has_no_layer = visible.iter().any(|(node, _)| !self.nodes_in_motion.contains(node));
        if some_visible_transform_has_no_layer {
            self.nodes_in_motion = visible.into_iter().map(|(node, _)| node).collect();
            self.nodes_in_motion.sort_unstable();
        }
        &self.nodes_in_motion
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const FRAME: i64 = 16;
    const NODE: SpatialNodeIndex = SpatialNodeIndex(3);
    const VIEWPORT_AREA: i64 = 1_000;

    fn at(milliseconds: i64) -> MonotonicTime {
        MonotonicTime::from_nanoseconds(milliseconds * 1_000_000)
    }

    fn move_every_frame(
        transforms: &mut TransformsInMotion,
        node: SpatialNodeIndex,
        start: i64,
        frame_count: i64,
    ) -> i64 {
        for frame in 0..frame_count {
            transforms.latest_note = at(start + frame * FRAME);
            transforms.transform_changed(node, transforms.latest_note);
        }
        start + (frame_count - 1) * FRAME
    }

    #[test]
    fn only_a_transform_that_changes_steadily_comes_into_motion() {
        let mut transforms = TransformsInMotion::default();
        move_every_frame(&mut transforms, NODE, 0, 3);
        assert!(!transforms.some_transform_keeps_changing());
        for step in 0..20 {
            transforms.transform_changed(NODE, at(1_000 + step * 150));
        }
        assert!(!transforms.some_transform_keeps_changing());
        move_every_frame(&mut transforms, NODE, 10_000, 4);
        assert!(transforms.some_transform_keeps_changing());
        assert_eq!(transforms.transforms_to_choose_among(), Some(vec![NODE]));
    }

    #[test]
    fn a_transform_that_comes_back_into_motion_soon_is_kept_at_rest_for_longer() {
        let mut transforms = TransformsInMotion::default();
        let mut start = 0;
        for time_kept_at_rest in [1_000, 2_000, 4_000, 8_000, 8_000] {
            let latest_change = move_every_frame(&mut transforms, NODE, start, 10);
            assert!(!transforms.check(at(latest_change + time_kept_at_rest - 1)));
            assert!(transforms.check(at(latest_change + time_kept_at_rest)));
            assert!(!transforms.some_transform_keeps_changing());
            start = latest_change + time_kept_at_rest + 5_000;
        }
        let forgotten = start + 20_000;
        let tree = VisualContextTree::create_identity();
        transforms.tree_was_published(&tree, &tree, at(forgotten));
        let latest_change = move_every_frame(&mut transforms, NODE, forgotten, 10);
        assert!(transforms.check(at(latest_change + 1_000)));
    }

    #[test]
    fn what_shows_gets_layers_first_and_keeps_them_while_nothing_else_needs_them() {
        let mut transforms = TransformsInMotion::default();
        let (small, large, hidden) = (SpatialNodeIndex(1), SpatialNodeIndex(2), SpatialNodeIndex(3));
        assert_eq!(
            transforms.choose(&[(small, 10), (large, 1_000), (hidden, 0)], VIEWPORT_AREA),
            [small, large]
        );
        // One that scrolled out of view stays, until another comes into view.
        assert_eq!(
            transforms.choose(&[(small, 0), (large, 1_000), (hidden, 0)], VIEWPORT_AREA),
            [small, large]
        );
        assert_eq!(
            transforms.choose(&[(small, 0), (large, 1_000), (hidden, 5)], VIEWPORT_AREA),
            [large, hidden]
        );
        assert_eq!(transforms.choose(&[(hidden, 5)], VIEWPORT_AREA), [hidden]);
        let more_than_fit: Vec<(SpatialNodeIndex, i64)> = (0..=MAXIMUM_COUNT_OF_TRANSFORMS_IN_MOTION as u32)
            .map(|index| (SpatialNodeIndex(index), i64::from(index) + 1))
            .collect();
        let chosen = transforms.choose_with(&more_than_fit, VIEWPORT_AREA, WhenTooManyShow::GiveLayersToLargest);
        assert_eq!(chosen.len(), MAXIMUM_COUNT_OF_TRANSFORMS_IN_MOTION);
        assert!(!chosen.contains(&SpatialNodeIndex(0)));
    }

    #[test]
    fn none_gets_a_layer_while_too_many_show_where_a_phone_composites_them() {
        let mut transforms = TransformsInMotion::default();
        let mut count_of_layers_with = |count_that_shows: usize| {
            let transforms_with_visible_areas: Vec<(SpatialNodeIndex, i64)> = (0..count_that_shows as u32)
                .map(|index| (SpatialNodeIndex(index), 1))
                .collect();
            transforms
                .choose_with(
                    &transforms_with_visible_areas,
                    VIEWPORT_AREA,
                    WhenTooManyShow::GiveNoLayers,
                )
                .len()
        };
        let all_that_fit = MAXIMUM_COUNT_OF_TRANSFORMS_IN_MOTION;
        assert_eq!(count_of_layers_with(all_that_fit), all_that_fit);
        assert_eq!(count_of_layers_with(all_that_fit + 1), 0);
        // They get layers again once clearly fewer show.
        assert_eq!(count_of_layers_with(all_that_fit), 0);
        assert_eq!(count_of_layers_with(COUNT_THAT_FITS_AGAIN + 1), 0);
        assert_eq!(count_of_layers_with(COUNT_THAT_FITS_AGAIN), COUNT_THAT_FITS_AGAIN);
        assert_eq!(count_of_layers_with(all_that_fit), all_that_fit);
        // So they do after all of them came to rest.
        assert_eq!(count_of_layers_with(all_that_fit + 1), 0);
        assert_eq!(transforms.transforms_to_choose_among(), None);
        let all_that_fit_show: Vec<(SpatialNodeIndex, i64)> = (0..all_that_fit as u32)
            .map(|index| (SpatialNodeIndex(index), 1))
            .collect();
        let chosen = transforms.choose_with(&all_that_fit_show, VIEWPORT_AREA, WhenTooManyShow::GiveNoLayers);
        assert_eq!(chosen.len(), all_that_fit);
    }

    #[test]
    fn none_gets_a_layer_where_overlapping_content_keeps_changing_on_a_phone() {
        let nodes: Vec<SpatialNodeIndex> = (0..4).map(SpatialNodeIndex).collect();
        let areas_of = |area: i64| -> Vec<(SpatialNodeIndex, i64)> { nodes.iter().map(|&node| (node, area)).collect() };
        let mut transforms = TransformsInMotion::default();
        let mut now = 0;
        let mut move_for = |transforms: &mut TransformsInMotion, frame_count: i64, changed_share: Option<f32>| {
            for _ in 0..frame_count {
                now += FRAME;
                transforms.latest_note = at(now);
                for &node in &nodes {
                    transforms.transform_changed(node, at(now));
                }
                if let Some(share) = changed_share {
                    let changes: Vec<(SpatialNodeIndex, f32)> = nodes.iter().map(|&node| (node, share)).collect();
                    transforms.content_changed(&changes, at(now));
                }
            }
        };
        let count_of_layers = |transforms: &mut TransformsInMotion, area: i64, when: WhenTooManyShow| {
            transforms.choose_with(&areas_of(area), VIEWPORT_AREA, when).len()
        };

        // Content that stays the same gets layers, however large.
        move_for(&mut transforms, 10, None);
        assert_eq!(count_of_layers(&mut transforms, 900, WhenTooManyShow::GiveNoLayers), 4);
        // So does content that changed a few times.
        move_for(&mut transforms, 3, Some(1.0));
        assert_eq!(count_of_layers(&mut transforms, 900, WhenTooManyShow::GiveNoLayers), 4);

        move_for(&mut transforms, 10, Some(1.0));
        assert_eq!(
            count_of_layers(&mut transforms, 900, WhenTooManyShow::GiveLayersToLargest),
            4
        );
        assert_eq!(count_of_layers(&mut transforms, 900, WhenTooManyShow::GiveNoLayers), 0);
        // It gets layers again once it covers clearly less than the viewport.
        assert_eq!(count_of_layers(&mut transforms, 200, WhenTooManyShow::GiveNoLayers), 0);
        assert_eq!(count_of_layers(&mut transforms, 180, WhenTooManyShow::GiveNoLayers), 4);
        assert_eq!(count_of_layers(&mut transforms, 250, WhenTooManyShow::GiveNoLayers), 4);
        assert_eq!(count_of_layers(&mut transforms, 251, WhenTooManyShow::GiveNoLayers), 0);

        // Small parts that change count for no more than they cover, and larger ones only if they keep changing.
        move_for(&mut transforms, 4, Some(0.05));
        assert_eq!(count_of_layers(&mut transforms, 900, WhenTooManyShow::GiveNoLayers), 4);
        move_for(&mut transforms, 1, Some(1.0));
        assert_eq!(count_of_layers(&mut transforms, 900, WhenTooManyShow::GiveNoLayers), 4);
        move_for(&mut transforms, 3, Some(1.0));
        assert_eq!(count_of_layers(&mut transforms, 900, WhenTooManyShow::GiveNoLayers), 0);

        // It also gets them once it stays the same for a while.
        move_for(&mut transforms, 40, None);
        assert_eq!(count_of_layers(&mut transforms, 900, WhenTooManyShow::GiveNoLayers), 0);
        move_for(&mut transforms, 40, None);
        assert_eq!(count_of_layers(&mut transforms, 900, WhenTooManyShow::GiveNoLayers), 4);
    }

    #[test]
    fn a_choice_holds_for_a_while_unless_every_transform_came_to_rest() {
        let mut transforms = TransformsInMotion::default();
        assert_eq!(transforms.transforms_to_choose_among(), None);
        let latest_change = move_every_frame(&mut transforms, NODE, 0, 10);
        assert_eq!(transforms.transforms_to_choose_among(), Some(vec![NODE]));
        transforms.choose(&[(NODE, 1)], VIEWPORT_AREA);
        assert!(!transforms.check(at(latest_change + 100)));
        assert_eq!(transforms.transforms_to_choose_among(), None);
        assert!(!transforms.check(at(latest_change + 250)));
        assert_eq!(transforms.transforms_to_choose_among(), Some(vec![NODE]));
        assert!(transforms.check(at(latest_change + 1_000)));
        assert_eq!(transforms.transforms_to_choose_among(), Some(Vec::new()));
        assert!(transforms.choose(&[], VIEWPORT_AREA).is_empty());
        assert_eq!(transforms.transforms_to_choose_among(), None);
    }
}
