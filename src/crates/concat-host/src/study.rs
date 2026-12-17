// SPDX-License-Identifier: AGPL-3.0-or-later

//! Footage looked through for what an edit can do by itself: where the
//! person stands, so a tall frame can follow them, and which moments would
//! make a good cover.
//!
//! [`Cutouts::follow`] finds the person a few times a second with the
//! models a cutout uses and [`path`] turns that into a camera a person
//! might have held: still while they stay about where they are, and a soft
//! move when they leave.

use std::sync::atomic::{AtomicBool, Ordering};

use concat_core::Halt;
use concat_core::time::{FrameRate, Rational};
use concat_media::{DecodeOptions, Decoder, FrameSource};
use concat_vision::{Mask, Segmenter};

use crate::cutout::{Cutouts, Progress};

/// How many times a second of footage the person is looked for.
const LOOKS: u32 = 4;
/// Less of the picture than this is nobody, only the model's doubt.
const LEAST: f64 = 0.008;
/// How long the camera takes to get to where the person went, in seconds.
const MOVE: f64 = 0.8;
/// Further than this between two looks is a new shot, not a step.
const SHOT: f64 = 0.28;

/// One look: seconds into the stretch, and where across the picture the
/// person's head and shoulders are, `0..=1`; `None` when nobody is there.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Seen {
    /// Seconds into the stretch.
    pub at: f64,
    /// Across the picture, from its left.
    pub x: Option<f64>,
}

/// Where across the picture the upper part of the person is, and how much
/// of the picture they cover. The upper part, since it is the face that
/// has to stay in: an arm held out would drag the middle of the whole.
fn person(mask: &Mask) -> Option<(f64, f64)> {
    let (width, height) = (mask.width() as usize, mask.height() as usize);
    let bytes = mask.bytes();
    if width == 0 || height == 0 || bytes.len() < width * height {
        return None;
    }
    let rows = || bytes.chunks_exact(width).take(height);
    let inside = |value: &u8| *value > 127;
    let total: usize = rows().map(|row| row.iter().filter(|v| inside(v)).count()).sum();
    let share = total as f64 / (width * height) as f64;
    if share < LEAST {
        return None;
    }
    let (mut count, mut across) = (0usize, 0.0);
    for row in rows() {
        for (x, _) in row.iter().enumerate().filter(|(_, v)| inside(v)) {
            count += 1;
            across += x as f64 + 0.5;
        }
        if count * 3 > total {
            break;
        }
    }
    (count > 0).then(|| (across / count as f64 / width as f64, share))
}

fn middle(values: &mut [f64]) -> Option<f64> {
    values.sort_by(f64::total_cmp);
    values.get(values.len() / 2).copied()
}

/// The camera over a stretch: where its middle is at each key, across the
/// picture, as (seconds, `0..=1`). `half` is half of what the frame shows
/// of the picture's width. Empty when nobody was seen.
pub fn path(seen: &[Seen], half: f64) -> Vec<(f64, f64)> {
    // Nobody for a moment: they are where they were.
    let Some(first) = seen.iter().find_map(|look| look.x) else {
        return Vec::new();
    };
    let mut last = first;
    let held: Vec<(f64, f64)> = seen
        .iter()
        .map(|look| {
            last = look.x.unwrap_or(last);
            (look.at, last)
        })
        .collect();
    // One look gone wrong is not a step.
    let steady: Vec<(f64, f64)> = (0..held.len())
        .map(|at| {
            let mut near: Vec<f64> = held[at.saturating_sub(1)..(at + 2).min(held.len())]
                .iter()
                .map(|look| look.1)
                .collect();
            (held[at].0, middle(&mut near).unwrap_or(held[at].1))
        })
        .collect();
    let ahead = |from: usize| {
        let to = (from + LOOKS as usize).min(steady.len());
        let mut next: Vec<f64> = steady[from..to].iter().map(|look| look.1).collect();
        middle(&mut next).unwrap_or(first)
    };
    let slack = (half * 0.26).max(0.02);
    let mut at = ahead(0);
    let mut keys = vec![(0.0, at)];
    let mut busy = 0.0;
    for (index, &(time, x)) in steady.iter().enumerate().skip(1) {
        if time < busy || (x - at).abs() <= slack {
            continue;
        }
        let jumped = (x - steady[index - 1].1).abs() > SHOT;
        let to = ahead(index);
        if (to - at).abs() <= slack * 0.5 {
            continue;
        }
        let (leave, arrive) = if jumped {
            (time - 0.5 / f64::from(LOOKS), time - 0.5 / f64::from(LOOKS) + 0.04)
        } else {
            // A little before it was noticed, as an operator who saw it coming.
            (time - 0.25, time - 0.25 + MOVE)
        };
        let leave = leave.max(busy + 0.02);
        keys.push((leave, at));
        keys.push((arrive.max(leave + 0.04), to));
        busy = arrive.max(leave + 0.04);
        at = to;
    }
    keys
}

/// A moment that might be a cover.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Moment {
    /// Seconds on the timeline.
    pub time: f64,
    /// How good it is beside the others, `0..=1`.
    pub score: f64,
    /// Somebody is in it.
    pub person: bool,
}

/// A moment to look at: the file, the second of it, whether it is a still,
/// and where it is on the timeline.
#[derive(Clone, Debug)]
pub struct Candidate {
    /// The file.
    pub file: String,
    /// Seconds into it.
    pub at: f64,
    /// A picture, not footage.
    pub still: bool,
    /// Seconds on the timeline.
    pub time: f64,
}

/// What a frame is like, for [`covers`].
struct Glance {
    time: f64,
    sharp: f64,
    light: f64,
    colour: f64,
    person: f64,
    thumb: Vec<f64>,
}

/// How a picture does as a cover, but for how sharp it is beside the rest.
fn glance(time: f64, pixels: &[u8], width: usize, height: usize, seen: Option<(f64, f64)>) -> Glance {
    let luma: Vec<f64> = pixels
        .chunks_exact(4)
        .map(|p| 0.2126 * f64::from(p[0]) + 0.7152 * f64::from(p[1]) + 0.0722 * f64::from(p[2]))
        .collect();
    let mut edges = 0.0;
    for y in 1..height.saturating_sub(1) {
        for x in 1..width.saturating_sub(1) {
            let i = y * width + x;
            edges += (4.0 * luma[i] - luma[i - 1] - luma[i + 1] - luma[i - width] - luma[i + width]).abs();
        }
    }
    let count = luma.len().max(1) as f64;
    let mean = luma.iter().sum::<f64>() / count / 255.0;
    let spread = (luma.iter().map(|v| (v / 255.0 - mean).powi(2)).sum::<f64>() / count).sqrt();
    let colour = pixels
        .chunks_exact(4)
        .map(|p| f64::from(p[0].max(p[1]).max(p[2]) - p[0].min(p[1]).min(p[2])) / 255.0)
        .sum::<f64>()
        / count;
    // An 8 by 8 sketch, to tell two pictures of the same thing.
    let mut thumb = vec![0.0; 64];
    for (i, value) in luma.iter().enumerate() {
        let (x, y) = (i % width, i / width);
        thumb[(y * 8 / height.max(1)).min(7) * 8 + (x * 8 / width.max(1)).min(7)] += value * 64.0 / count / 255.0;
    }
    Glance {
        time,
        sharp: edges / count,
        light: (1.0 - (mean - 0.48).abs() / 0.48).clamp(0.0, 1.0) * 0.5 + (spread / 0.22).min(1.0) * 0.5,
        colour: (colour / 0.35).min(1.0),
        // Big enough to be seen, and near the middle.
        person: seen.map_or(0.0, |(x, share)| {
            (share / 0.12).min(1.0) * (1.0 - (x - 0.5).abs()).clamp(0.4, 1.0)
        }),
        thumb,
    }
}

/// The `count` best of what was seen, the best first, no two alike.
fn best(seen: &[Glance], count: usize) -> Vec<Moment> {
    let sharpest = seen.iter().map(|g| g.sharp).fold(1e-6, f64::max);
    let mut scored: Vec<(f64, &Glance)> = seen
        .iter()
        .map(|g| {
            let score = 0.35 * (g.sharp / sharpest).sqrt() + 0.25 * g.light + 0.1 * g.colour + 0.3 * g.person;
            (score, g)
        })
        .collect();
    scored.sort_by(|a, b| b.0.total_cmp(&a.0));
    // Unlike the rest is no merit by itself: a black frame always is.
    let least = scored.first().map_or(0.0, |one| one.0 * 0.6);
    scored.retain(|one| one.0 >= least);
    let alike = |a: &Glance, b: &Glance| {
        a.thumb.iter().zip(&b.thumb).map(|(x, y)| (x - y).abs()).sum::<f64>() / 64.0
    };
    let mut taken: Vec<(f64, &Glance)> = Vec::new();
    // Strict first; a video of one shot has to be content with less.
    for apart in [0.06, 0.025, 0.0] {
        for &(score, glance) in &scored {
            if taken.len() >= count {
                break;
            }
            if taken.iter().all(|(_, other)| other.time != glance.time && alike(other, glance) >= apart) {
                taken.push((score, glance));
            }
        }
    }
    taken
        .into_iter()
        .map(|(score, glance)| Moment {
            time: glance.time,
            score,
            person: glance.person > 0.0,
        })
        .collect()
}

impl Cutouts {
    /// Looks for the person in `file` from `start` for `window` seconds.
    /// The model is fetched first when it is missing; with no network the
    /// one the app carries does.
    pub fn follow(
        &self,
        file: &str,
        size: (u32, u32),
        still: bool,
        start: f64,
        window: f64,
        cancel: &AtomicBool,
        progress: &mut dyn FnMut(Progress),
    ) -> Result<Vec<Seen>, Halt> {
        // The models keep a memory from one frame to the next: not while a
        // cutout is at it.
        let _turn = loop {
            if cancel.load(Ordering::Relaxed) {
                return Err(Halt::Cancelled);
            }
            match self.turn() {
                Ok(turn) => break turn,
                Err(_) => std::thread::sleep(std::time::Duration::from_millis(100)),
            }
        };
        let model = self.person_or_selfie(cancel, progress)?;
        let (width, height) = model.input_size(size.0, size.1);
        let total = if still { 1 } else { ((window * f64::from(LOOKS)).ceil() as u64).max(1) };
        let mut options = DecodeOptions::default().scaled_to(width, height).limited_to(total);
        if !still {
            options = options
                .starting_at(Rational::new((start.max(0.0) * 1000.0) as i64, 1000))
                .at_rate(FrameRate::new(Rational::new(i64::from(LOOKS), 1)));
        }
        let mut decoder = Decoder::open(file, &options).map_err(|error| error.to_string())?;
        model.begin();
        let mut seen = Vec::with_capacity(total as usize);
        for index in 0..total {
            if cancel.load(Ordering::Relaxed) {
                return Err(Halt::Cancelled);
            }
            let Some(frame) = decoder.next_frame().map_err(|error| error.to_string())? else {
                break;
            };
            let found = person(&model.mask(&frame)?);
            seen.push(Seen {
                at: index as f64 / f64::from(LOOKS),
                x: found.map(|(x, _)| x),
            });
            progress(Progress::Analysing((index + 1) as f32 / total as f32));
        }
        Ok(seen)
    }
}

/// Looks at every candidate and gives the `count` that would make the best
/// covers: sharp, well lit, with somebody in them, and unlike one another.
pub fn covers(
    candidates: &[Candidate],
    count: usize,
    cancel: &AtomicBool,
    progress: &mut dyn FnMut(f32),
) -> Result<Vec<Moment>, Halt> {
    let model = Segmenter::selfie()?;
    let mut seen = Vec::new();
    let mut trouble = None;
    for (index, candidate) in candidates.iter().enumerate() {
        if cancel.load(Ordering::Relaxed) {
            return Err(Halt::Cancelled);
        }
        let (width, height) = model.input_size(1, 1);
        let mut options = DecodeOptions::default().scaled_to(width, height).limited_to(1);
        if !candidate.still {
            options = options.starting_at(Rational::new((candidate.at.max(0.0) * 1000.0) as i64, 1000));
        }
        let frame = Decoder::open(&candidate.file, &options)
            .map_err(|error| error.to_string())
            .and_then(|mut decoder| decoder.next_frame().map_err(|error| error.to_string()));
        match frame {
            Ok(Some(frame)) => {
                let found = model.mask(&frame).ok().as_ref().and_then(person);
                let (width, height) = (frame.width() as usize, frame.height() as usize);
                if frame.pixels().len() >= width * height * 4 {
                    seen.push(glance(candidate.time, &frame.pixels()[..width * height * 4], width, height, found));
                }
            }
            Ok(None) => {}
            Err(error) => trouble = Some(error),
        }
        progress((index + 1) as f32 / candidates.len() as f32);
    }
    match trouble {
        Some(error) if seen.is_empty() => Err(error.into()),
        _ => Ok(best(&seen, count)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn looks(xs: &[f64]) -> Vec<Seen> {
        xs.iter()
            .enumerate()
            .map(|(i, &x)| Seen { at: i as f64 / f64::from(LOOKS), x: (x >= 0.0).then_some(x) })
            .collect()
    }

    #[test]
    fn a_person_who_stays_gets_a_camera_that_stays() {
        let keys = path(&looks(&[0.4, 0.41, 0.39, 0.42, -1.0, 0.4, 0.38, 0.41]), 0.16);
        assert_eq!(keys.len(), 1, "{keys:?}");
        assert!((keys[0].1 - 0.4).abs() < 0.03);
    }

    #[test]
    fn a_person_who_walks_is_followed_in_order() {
        let keys = path(&looks(&[0.2, 0.2, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.8, 0.8, 0.8, 0.8, 0.8]), 0.16);
        assert!(keys.windows(2).all(|pair| pair[1].0 > pair[0].0), "{keys:?}");
        assert!((keys.last().expect("a key").1 - 0.8).abs() < 0.06, "{keys:?}");
    }

    #[test]
    fn nobody_there_is_no_path() {
        assert!(path(&looks(&[-1.0, -1.0]), 0.2).is_empty());
    }
}
