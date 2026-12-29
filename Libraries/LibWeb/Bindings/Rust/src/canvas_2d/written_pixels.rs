/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

//! The pixels that putImageData() wrote to a rectangle of a canvas, kept for a getImageData() of that rectangle. Scripts
//! that change the pixels of a canvas over and over read what they wrote before, and would wait for the Compositor and
//! the GPU each time.
//!
//! A canvas holds premultiplied pixels, so a translucent color can come back a little different from how it was written.
//! Pixels are therefore only kept if each is known to come back as it is: an opaque pixel does, and so does a color that
//! came back from the canvas before.

use std::collections::HashSet;

type Rgba = [u8; 4];

const TRANSPARENT_BLACK: Rgba = [0; 4];

/// Pixels with more translucent colors than this are read back from the canvas instead.
const LARGEST_NUMBER_OF_TRANSLUCENT_COLORS: usize = 16 * 1024;

/// Colors that are neither opaque nor transparent black, and came back from the canvas.
#[derive(Default)]
pub(crate) struct TranslucentColors {
    colors: HashSet<Rgba>,
}

impl TranslucentColors {
    /// The colors of rows of RGBA8888 pixels that were read back, or None if there are too many.
    pub(crate) fn of_rows<'a>(rows: impl Iterator<Item = &'a [u8]>) -> Option<Self> {
        let mut colors = HashSet::new();
        let mut last_color = TRANSPARENT_BLACK;
        for row in rows {
            for &color in row.as_chunks::<4>().0 {
                // OPTIMIZATION: Neighboring pixels often have the same color.
                if color[3] == u8::MAX || color == last_color || color == TRANSPARENT_BLACK {
                    continue;
                }
                last_color = color;
                if colors.insert(color) && colors.len() > LARGEST_NUMBER_OF_TRANSLUCENT_COLORS {
                    return None;
                }
            }
        }
        Some(Self { colors })
    }

    /// Whether a canvas gives back each of the RGBA8888 pixels as it is after they are written to it.
    pub(crate) fn come_back_unchanged(&self, pixels: &[u8], canvas_has_alpha: bool) -> bool {
        let mut last_color = TRANSPARENT_BLACK;
        pixels.as_chunks::<4>().0.iter().all(|&color| {
            if color[3] == u8::MAX {
                return true;
            }
            // A canvas without alpha makes every pixel opaque.
            if !canvas_has_alpha {
                return false;
            }
            if color == last_color || color == TRANSPARENT_BLACK {
                return true;
            }
            last_color = color;
            self.colors.contains(&color)
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const OPAQUE: Rgba = [10, 20, 30, 255];
    const TRANSLUCENT: Rgba = [255, 128, 0, 100];

    fn colors_of(pixels: &[Rgba]) -> TranslucentColors {
        TranslucentColors::of_rows(core::iter::once(pixels.as_flattened())).expect("there are few colors")
    }

    #[test]
    fn opaque_and_empty_pixels_come_back() {
        let colors = TranslucentColors::default();
        assert!(colors.come_back_unchanged([OPAQUE, [0; 4], [255; 4]].as_flattened(), true));
    }

    #[test]
    fn a_transparent_color_does_not_come_back() {
        let colors = colors_of(&[OPAQUE, TRANSLUCENT]);
        assert!(!colors.come_back_unchanged([OPAQUE, [50, 100, 200, 0]].as_flattened(), true));
    }

    #[test]
    fn only_translucent_colors_that_came_back_before_do() {
        let colors = colors_of(&[[0; 4], OPAQUE, TRANSLUCENT, TRANSLUCENT]);
        assert!(colors.come_back_unchanged([TRANSLUCENT, OPAQUE, TRANSLUCENT].as_flattened(), true));
        assert!(!colors.come_back_unchanged([TRANSLUCENT, [255, 129, 0, 100]].as_flattened(), true));
    }

    #[test]
    fn a_canvas_without_alpha_only_gives_back_opaque_pixels() {
        let colors = colors_of(&[TRANSLUCENT]);
        assert!(colors.come_back_unchanged(&OPAQUE, false));
        assert!(!colors.come_back_unchanged(&[0; 4], false));
        assert!(!colors.come_back_unchanged(&TRANSLUCENT, false));
    }

    #[test]
    fn too_many_colors_are_not_kept() {
        let pixels: Vec<Rgba> = (0..=LARGEST_NUMBER_OF_TRANSLUCENT_COLORS)
            .map(|index| {
                let [.., high, low] = index.to_be_bytes();
                [high, low, 0, 100]
            })
            .collect();
        assert!(TranslucentColors::of_rows(core::iter::once(pixels.as_flattened())).is_none());
        assert!(TranslucentColors::of_rows(core::iter::once(pixels[1..].as_flattened())).is_some());
    }
}
