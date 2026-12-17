// SPDX-License-Identifier: AGPL-3.0-or-later

//! How a clip sounds and looks, measured, and what would set it right.
//!
//! Sound is measured as broadcast does it (ITU-R BS.1770): the ear's
//! weighting, the power of every 400 ms, and the quiet stretches left out,
//! so a voice with long pauses is as loud as the same voice without them.
//! [`volumes`] then finds the gain each clip takes to sit level with the
//! rest, one level for the voices and one under it for the music.
//!
//! A picture is measured over a dozen frames across the clip: how dark its
//! middle is, how much of the range it uses, and which way its greys lean.
//! [`Look::adjust`] is the colour panel (`concat.adjust`) set to mend that,
//! on the cautious side: a picture that is dark or coloured on purpose is
//! only met halfway, and one that is fine is left alone.

use std::sync::atomic::{AtomicBool, Ordering};

use concat_core::Halt;
use concat_core::frame::Frame;
use concat_core::time::Rational;
use concat_media::{AudioDecoder, AudioOptions, DecodeOptions, Decoder, FrameSource, SampleFormat};

/// The rate the weighting's numbers are for.
const RATE: u32 = 48_000;
/// Read at a time, in seconds, so an hour of sound is never held whole.
const READ: f64 = 60.0;
/// Where a voice is brought to, in LUFS: what the platforms play at, with a
/// little room.
const VOICE: f64 = -16.0;
/// How far the voices may all be held down so that the quietest can reach
/// them without breaking up.
const VOICE_LOWEST: f64 = -20.0;
/// How far under the voices music sits.
const MUSIC_UNDER: f64 = 12.0;
/// The highest a sample may reach, in dB under full scale.
const CEILING: f64 = -1.0;
/// The most a clip is turned up: past it, it is its noise that gets loud.
const LIFT: f64 = 18.0;
/// Frames looked at across a clip.
const LOOKS: usize = 12;
/// Their longer side, in pixels.
const SIDE: u32 = 160;

/// How loud a stretch of sound is.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Loudness {
    /// Integrated loudness, in LUFS.
    pub lufs: f64,
    /// Its highest sample, in dB under full scale; the one in ten thousand
    /// that is a click aside.
    pub peak: f64,
}

/// One of the weighting's two filters.
struct Biquad {
    b: [f64; 3],
    a: [f64; 2],
    z: [f64; 2],
}

impl Biquad {
    fn run(&mut self, x: f64) -> f64 {
        let y = self.b[0] * x + self.z[0];
        self.z[0] = self.b[1] * x - self.a[0] * y + self.z[1];
        self.z[1] = self.b[2] * x - self.a[1] * y;
        y
    }
}

/// Sound measured as it comes.
struct Meter {
    shelf: Biquad,
    high: Biquad,
    /// Power summed over the 100 ms under way, and how many samples.
    sum: f64,
    count: u32,
    /// The mean power of each 100 ms done.
    tenths: Vec<f64>,
    /// How many samples fell at each tenth of a dB under full scale.
    heights: Vec<u64>,
    total: u64,
}

impl Meter {
    fn new() -> Meter {
        Meter {
            shelf: Biquad {
                b: [1.535_124_859_586_97, -2.691_696_189_406_38, 1.198_392_810_852_85],
                a: [-1.690_659_293_182_41, 0.732_480_774_215_85],
                z: [0.0; 2],
            },
            high: Biquad {
                b: [1.0, -2.0, 1.0],
                a: [-1.990_047_454_833_98, 0.990_072_250_366_21],
                z: [0.0; 2],
            },
            sum: 0.0,
            count: 0,
            tenths: Vec::new(),
            heights: vec![0; 1000],
            total: 0,
        }
    }

    fn take(&mut self, samples: &[f32]) {
        for &sample in samples {
            let x = if sample.is_finite() { f64::from(sample) } else { 0.0 };
            let under = (-200.0 * x.abs().max(1e-9).log10()).max(0.0) as usize;
            self.heights[under.min(999)] += 1;
            self.total += 1;
            let shelved = self.shelf.run(x);
            let y = self.high.run(shelved);
            self.sum += y * y;
            self.count += 1;
            if self.count == RATE / 10 {
                self.tenths.push(self.sum / f64::from(self.count));
                self.sum = 0.0;
                self.count = 0;
            }
        }
    }

    /// `None` for silence, or for too little to say.
    fn done(&self) -> Option<Loudness> {
        let lufs = |power: f64| -0.691 + 10.0 * power.max(1e-12).log10();
        let mean = |powers: &[f64]| powers.iter().sum::<f64>() / powers.len() as f64;
        let blocks: Vec<f64> = if self.tenths.len() < 4 {
            self.tenths.clone()
        } else {
            self.tenths.windows(4).map(mean).collect()
        };
        let heard: Vec<f64> = blocks.into_iter().filter(|power| lufs(*power) > -70.0).collect();
        if heard.is_empty() {
            return None;
        }
        let gate = lufs(mean(&heard)) - 10.0;
        let loud: Vec<f64> = heard.into_iter().filter(|power| lufs(*power) > gate).collect();
        if loud.is_empty() {
            return None;
        }
        let spare = self.total / 10_000;
        let mut above = 0;
        let peak = self.heights.iter().position(|&count| {
            above += count;
            above > spare
        })?;
        Some(Loudness {
            lufs: lufs(mean(&loud)),
            peak: -(peak as f64) / 10.0,
        })
    }
}

/// The loudness of `file`'s sound from `start` for `window` seconds, at
/// full volume. `None` when there is nothing to hear.
pub fn loudness(
    file: &str,
    stream: Option<u32>,
    start: f64,
    window: f64,
    cancel: &AtomicBool,
) -> Result<Option<Loudness>, Halt> {
    let mut meter = Meter::new();
    let mut at = 0.0;
    while at < window {
        if cancel.load(Ordering::Relaxed) {
            return Err(Halt::Cancelled);
        }
        let options = AudioOptions {
            start: Some(start + at),
            duration: Some((window - at).min(READ)),
            filters: Vec::new(),
            rate: RATE,
            channels: 1,
            format: SampleFormat::F32,
            stream: stream.map(|index| index as usize),
            stretch: None,
        };
        let samples = AudioDecoder::open(file, &options)
            .and_then(|mut decoder| decoder.collect_f32())
            .map_err(|error| error.to_string())?;
        if samples.is_empty() {
            break;
        }
        meter.take(&samples);
        at += READ;
    }
    Ok(meter.done())
}

/// The volume each clip takes, in the order given: the voices level with
/// one another, and the music [`MUSIC_UNDER`] them. `true` is music.
///
/// The voices meet at [`VOICE`], or a little lower when one of them cannot
/// go that high without breaking up, as nothing holds the mix's peaks down.
/// Music with no voice to make room for goes there itself.
pub fn volumes(clips: &[(Loudness, bool)]) -> Vec<f64> {
    let reach = |sound: &Loudness| sound.lufs + (CEILING - sound.peak).clamp(0.0, LIFT);
    let level = clips
        .iter()
        .filter(|(_, music)| !music)
        .map(|(sound, _)| reach(sound))
        .fold(VOICE, f64::min)
        .max(VOICE_LOWEST);
    let spoken = clips.iter().any(|(_, music)| !music);
    clips
        .iter()
        .map(|(sound, music)| {
            let wanted = if *music && spoken { level - MUSIC_UNDER } else { level };
            let gain = (wanted - sound.lufs).min((CEILING - sound.peak).clamp(0.0, LIFT));
            (10f64.powf(gain / 20.0) * 100.0).round() / 100.0
        })
        .collect()
}

/// What a clip's picture is like, in levels of the screen, `0..=1`.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Look {
    /// Darker than all but one in a hundred of its pixels.
    pub black: f64,
    /// Its middle.
    pub middle: f64,
    /// Brighter than all but one in a hundred.
    pub white: f64,
    /// How rich its colours are on average.
    pub colour: f64,
    /// Red over blue in its greys, in light; 1 is neutral. `None` without
    /// enough grey to tell.
    pub lean: Option<f64>,
}

fn light(level: f64) -> f64 {
    if level <= 0.040_45 {
        level / 12.92
    } else {
        ((level + 0.055) / 1.055).powf(2.4)
    }
}

/// [`Look`] over the pixels of several frames.
struct Eye {
    levels: [u64; 256],
    colour: f64,
    grey: (f64, f64, u64),
    total: u64,
}

impl Eye {
    fn see(&mut self, pixels: &[u8]) {
        for pixel in pixels.chunks_exact(4) {
            // A hole in a picture says nothing of its colour.
            if pixel[3] < 128 {
                continue;
            }
            let [r, g, b] = [pixel[0], pixel[1], pixel[2]].map(|v| f64::from(v) / 255.0);
            let luma = 0.2126 * r + 0.7152 * g + 0.0722 * b;
            self.levels[(luma * 255.0).round() as usize] += 1;
            self.total += 1;
            let (high, low) = (r.max(g).max(b), r.min(g).min(b));
            let rich = if high > 0.0 { (high - low) / high } else { 0.0 };
            self.colour += rich * high;
            // Greys, or what a cast made of them: not black, not burnt.
            if rich < 0.28 && luma > 0.2 && high < 0.97 {
                self.grey.0 += light(r);
                self.grey.1 += light(b);
                self.grey.2 += 1;
            }
        }
    }

    fn done(&self) -> Option<Look> {
        if self.total == 0 {
            return None;
        }
        let at = |share: f64| {
            let wanted = (self.total as f64 * share) as u64;
            let mut below = 0;
            let level = self.levels.iter().position(|&count| {
                below += count;
                below > wanted
            });
            level.unwrap_or(255) as f64 / 255.0
        };
        let (red, blue, greys) = self.grey;
        Some(Look {
            black: at(0.01),
            middle: at(0.5),
            white: at(0.99),
            colour: self.colour / self.total as f64,
            lean: (greys as f64 > self.total as f64 * 0.15 && blue > 0.0).then(|| red / blue),
        })
    }
}

/// Looks at `file` from `start` for `window` seconds; a still is one look.
pub fn look(
    file: &str,
    still: bool,
    size: (u32, u32),
    start: f64,
    window: f64,
    cancel: &AtomicBool,
) -> Result<Option<Look>, Halt> {
    let (width, height) = (f64::from(size.0.max(1)), f64::from(size.1.max(1)));
    let scale = (f64::from(SIDE) / width.max(height)).min(1.0);
    let even = |edge: f64| ((edge * scale / 2.0).round() as u32 * 2).max(2);
    let mut eye = Eye {
        levels: [0; 256],
        colour: 0.0,
        grey: (0.0, 0.0, 0),
        total: 0,
    };
    let looks = if still { 1 } else { LOOKS };
    let mut trouble = None;
    for turn in 0..looks {
        if cancel.load(Ordering::Relaxed) {
            return Err(Halt::Cancelled);
        }
        let mut options = DecodeOptions::default()
            .scaled_to(even(width), even(height))
            .limited_to(1);
        if !still {
            let at = start + window * (turn as f64 + 0.5) / looks as f64;
            options = options.starting_at(Rational::new((at.max(0.0) * 1000.0) as i64, 1000));
        }
        let frame: Result<Option<Frame>, String> = Decoder::open(file, &options)
            .map_err(|error| error.to_string())
            .and_then(|mut decoder| decoder.next_frame().map_err(|error| error.to_string()));
        match frame {
            Ok(Some(frame)) => eye.see(frame.pixels()),
            Ok(None) => {}
            Err(error) => trouble = Some(error),
        }
    }
    match (eye.done(), trouble) {
        (None, Some(error)) => Err(error.into()),
        (found, _) => Ok(found),
    }
}

/// Red over blue in daylight of `kelvin`, in light (CIE's D series).
fn daylight(kelvin: f64) -> f64 {
    let t = 1000.0 / kelvin;
    let x = if kelvin <= 7000.0 {
        0.244_063 + 0.099_11 * t + 2.9678 * t * t - 4.607 * t * t * t
    } else {
        0.237_040 + 0.247_48 * t + 1.9018 * t * t - 2.0064 * t * t * t
    };
    let y = -3.0 * x * x + 2.87 * x - 0.275;
    let (x, z) = (x / y, (1.0 - x - y) / y);
    let red = 3.2406 * x - 1.5372 - 0.4986 * z;
    let blue = 0.0557 * x - 0.2040 + 1.0570 * z;
    red / blue.max(1e-6)
}

impl Look {
    /// The colour panel's knobs that would mend it, the ones worth turning
    /// only. Empty for a picture that is fine as it is.
    pub fn adjust(&self) -> Vec<(&'static str, f64)> {
        let mut out = Vec::new();
        // Light: the middle brought halfway to where a lit face sits, held
        // to what the brightest parts have room for.
        let aim = self.middle.clamp(0.36, 0.60);
        let mut stops = 0.6 * (light(aim) / light(self.middle.max(0.04))).log2();
        if stops > 0.0 {
            let room = (light(0.985) / light(self.white.max(0.2))).log2().max(0.0);
            // A lamp or a window may burn a little for the rest to be seen.
            stops = stops.min(room + 0.35).min(1.2);
        }
        stops = (stops.max(-0.8) * 20.0).round() / 20.0;
        if stops.abs() >= 0.1 {
            out.push(("exposure", stops));
        }
        // Range: a washed out picture gets its blacks and some contrast back.
        if self.black > 0.07 {
            out.push(("blacks", -((self.black - 0.03) * 400.0).min(45.0).round()));
        }
        let range = self.white - self.black;
        if range < 0.8 {
            out.push(("contrast", ((0.8 - range) * 50.0).clamp(3.0, 16.0).round()));
        }
        // The greys' cast, half of it: a warm evening stays warm.
        if let Some(lean) = self.lean
            && !(0.87..=1.17).contains(&lean)
        {
            let wanted = daylight(6500.0) / lean.sqrt();
            let mut kelvin = 5000.0;
            while kelvin < 9000.0 && daylight(kelvin) > wanted {
                kelvin += 50.0;
            }
            if (kelvin - 6500.0_f64).abs() >= 150.0 {
                out.push(("temperature", kelvin));
            }
        }
        // Pale, but not black and white.
        if (0.04..0.16).contains(&self.colour) {
            out.push(("saturation", ((0.16 - self.colour) * 150.0).clamp(4.0, 14.0).round()));
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tone(level: f64, seconds: usize) -> Vec<f32> {
        (0..RATE as usize * seconds)
            .map(|i| (level * (std::f64::consts::TAU * 997.0 * i as f64 / f64::from(RATE)).sin()) as f32)
            .collect()
    }

    /// BS.1770's own check: a full 997 Hz tone in one channel is -3.01 LUFS.
    #[test]
    fn a_tone_measures_as_the_standard_says() {
        let mut meter = Meter::new();
        meter.take(&tone(1.0, 3));
        let found = meter.done().expect("a tone is heard");
        assert!((found.lufs + 3.01).abs() < 0.1, "{found:?}");
        assert!(found.peak > -0.2, "{found:?}");
    }

    #[test]
    fn a_pause_does_not_make_it_quieter_and_silence_is_nothing() {
        let mut meter = Meter::new();
        meter.take(&tone(0.1, 3));
        meter.take(&vec![0.0; RATE as usize * 6]);
        let found = meter.done().expect("a tone is heard");
        assert!((found.lufs + 23.01).abs() < 0.7, "{found:?}");
        let mut silent = Meter::new();
        silent.take(&vec![0.0; RATE as usize]);
        assert!(silent.done().is_none());
    }

    #[test]
    fn voices_meet_and_music_sits_under_them() {
        let sound = |lufs, peak| Loudness { lufs, peak };
        let found = volumes(&[
            (sound(-30.0, -18.0), false),
            (sound(-14.0, -1.0), false),
            (sound(-10.0, 0.0), true),
        ]);
        let after = |lufs: f64, volume: f64| lufs + 20.0 * volume.log10();
        assert!((after(-30.0, found[0]) - after(-14.0, found[1])).abs() < 0.3, "{found:?}");
        assert!((after(-14.0, found[1]) - after(-10.0, found[2]) - MUSIC_UNDER).abs() < 0.5, "{found:?}");
    }

    #[test]
    fn a_good_picture_is_left_alone_and_a_dark_one_lifted() {
        let good = Look { black: 0.02, middle: 0.45, white: 0.95, colour: 0.25, lean: Some(1.02) };
        assert!(good.adjust().is_empty(), "{:?}", good.adjust());
        let dark = Look { black: 0.01, middle: 0.15, white: 0.6, ..good };
        let knobs = dark.adjust();
        assert!(knobs.iter().any(|(key, value)| *key == "exposure" && *value > 0.4), "{knobs:?}");
        // Orange greys want a cooler light, which the panel has above 6500.
        let warm = Look { lean: Some(1.8), ..good };
        assert!(warm.adjust().iter().any(|(key, value)| *key == "temperature" && *value > 6600.0), "{:?}", warm.adjust());
    }
}
