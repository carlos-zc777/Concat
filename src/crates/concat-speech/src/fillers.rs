// SPDX-License-Identifier: AGPL-3.0-or-later

//! Filler words - "eh", "mmm", "uh", "um" - and where to cut them.
//!
//! Left to itself whisper tidies fillers away: over 92 clips of English and
//! 120 of Spanish talk it wrote 4 % and 0 % of them. Shown a line full of
//! them first ([`Lexicon::prompt`]) the base model wrote 93 % and 71 %, the
//! rest of the words no worse. Its own token times are too rough to cut by,
//! so each word is placed by DTW, which lands inside a filler but not on its
//! edges; the edges are where the sound dips either side ([`cut`]). One that
//! runs straight into the next word has no dip, and is not clean to cut.

use crate::words::Word;

/// Frames of [`levels`] a second.
const FRAMES: f64 = 100.0;
/// A dip is this far, in dB, under the filler's loudest frame.
const DIP: f32 = 10.0;
/// A filler this far under the talk around it was not said: whisper goes on
/// with "eh, eh, eh" over the silence at the end of a clip.
const UNHEARD: f32 = 15.0;

/// A filler heard in a clip, in seconds from the start of what was heard.
#[derive(Clone, Debug, PartialEq)]
pub struct Filler {
    /// Where to cut from.
    pub start: f64,
    /// Where to cut to.
    pub end: f64,
    /// The filler, as heard.
    pub text: String,
    /// A few words said before it.
    pub before: String,
    /// A few words said after it.
    pub after: String,
    /// A word of the language that is only sometimes a filler ("este").
    pub maybe: bool,
    /// The sound dips on both sides, so the cut takes nothing else with it.
    pub clean: bool,
}

/// What a language's fillers are.
pub(crate) struct Lexicon {
    /// The line whisper is shown first, so that it writes them.
    pub prompt: &'static str,
    /// Fillers with their repeated letters taken out: "ummm" is "um".
    sounds: &'static [&'static str],
    /// Words that are only sometimes fillers.
    maybes: &'static [&'static str],
}

const SPANISH: Lexicon = Lexicon {
    prompt: "Eh, bueno, este... mmm, pues, eh, yo creo que, este, ehm, sí.",
    sounds: &["eh", "ehm", "em", "emh", "ah", "ahm", "am", "amh", "hm", "uh", "um"],
    maybes: &["este"],
};

const ENGLISH: Lexicon = Lexicon {
    prompt: "Um, so, uh, I was, uh, you know, um, hmm, thinking, uh, about it.",
    sounds: &["uh", "um", "uhm", "hm", "ah", "er", "erm", "eh"],
    maybes: &[],
};

/// The fillers of a language, by its code; none for one not yet measured.
pub(crate) fn lexicon(language: &str) -> Option<&'static Lexicon> {
    match language {
        "es" => Some(&SPANISH),
        "en" => Some(&ENGLISH),
        _ => None,
    }
}

#[derive(Clone, Copy, PartialEq)]
enum Kind {
    Sound,
    Maybe,
}

impl Lexicon {
    fn kind(&self, word: &str) -> Option<Kind> {
        let plain: String = word
            .chars()
            .filter(|c| c.is_alphabetic())
            .flat_map(char::to_lowercase)
            .collect();
        if self.maybes.contains(&plain.as_str()) {
            return Some(Kind::Maybe);
        }
        // "mmm", and not the letter "m".
        if plain.len() > 1 && plain.chars().all(|c| c == 'm') {
            return Some(Kind::Sound);
        }
        let mut short = String::new();
        for c in plain.chars() {
            if !short.ends_with(c) {
                short.push(c);
            }
        }
        self.sounds.contains(&short.as_str()).then_some(Kind::Sound)
    }
}

/// The loudness of 16 kHz sound, in dBFS, a hundred frames a second.
pub(crate) fn levels(samples: &[f32]) -> Vec<f32> {
    samples
        .chunks(160)
        .map(|frame| {
            let power = frame
                .iter()
                .map(|&s| if s.is_finite() { s * s } else { 0.0 })
                .sum::<f32>()
                / frame.len() as f32;
            10.0 * (power + 1e-10).log10()
        })
        .collect()
}

/// How loud the talk is: most of its frames are quieter than this.
pub(crate) fn voice_level(levels: &[f32]) -> f32 {
    let mut sorted = levels.to_vec();
    sorted.sort_by(f32::total_cmp);
    sorted
        .get(sorted.len() * 7 / 10)
        .copied()
        .unwrap_or(f32::NEG_INFINITY)
}

/// Where the sound is quietest around `[from, to)` seconds of `levels`: where
/// a long sound may be parted without parting a word.
pub(crate) fn quietest(levels: &[f32], from: usize, to: usize) -> usize {
    const AROUND: usize = 10;
    let to = to.min(levels.len());
    (from..to)
        .min_by(|&a, &b| {
            let near = |at: usize| {
                let window = &levels[at.saturating_sub(AROUND)..(at + AROUND).min(levels.len())];
                window.iter().sum::<f32>() / window.len() as f32
            };
            near(a).total_cmp(&near(b))
        })
        .unwrap_or(to)
}

/// Where to cut a word out, in frames, and whether the sound dips both sides.
#[derive(Debug, PartialEq)]
struct Cut {
    from: usize,
    to: usize,
    clean: bool,
}

/// The cut round the word DTW put at frame `at`, between the words it put at
/// `before` and `after`. None where nothing was said loud enough to be it.
///
/// A sound is one swell: from its loudest frame outwards until it dips. A
/// word such as "este" has a silence of its own inside it, so its start is
/// looked for earlier, where the sound is quietest before it.
fn cut(
    levels: &[f32],
    at: usize,
    before: Option<usize>,
    after: Option<usize>,
    kind: Kind,
    voice: f32,
) -> Option<Cut> {
    let last = levels.len().checked_sub(1)?;
    let at = at.min(last);
    let whole = kind == Kind::Maybe;
    let left = before.unwrap_or(0).min(last);
    let right = after.unwrap_or(last).min(last);
    let low = if whole {
        left.max(at.saturating_sub(12))
    } else {
        (if before.is_some() { left + 2 } else { 0 }).max(at.saturating_sub(25))
    };
    let high = (at + 6).min(last);
    // DTW puts some words on one moment; the swell is then looked for there.
    let low = low.min(high);
    let peak = (low..=high).max_by(|&a, &b| levels[a].total_cmp(&levels[b]))?;
    if levels[peak] < voice - UNHEARD {
        return None;
    }
    let bar = levels[peak] - DIP;
    let quiet = |from: usize, to: usize| {
        (from..=to)
            .min_by(|&a, &b| levels[a].total_cmp(&levels[b]))
            .unwrap_or(from)
    };

    let mut to = peak;
    while to < last && levels[to] > bar && to < right {
        to += 1;
    }
    let ends = levels[to] <= bar || to == last;

    let (mut from, starts);
    if whole {
        let first = left.max(at.saturating_sub(60));
        let latest = at.saturating_sub(22);
        if latest > first {
            from = quiet(first, latest);
            starts = levels[from] <= bar;
            while starts && from < latest && levels[from + 1] <= bar {
                from += 1;
            }
        } else {
            from = first.min(peak);
            starts = false;
        }
    } else {
        from = peak;
        while from > left && levels[from] > bar {
            from -= 1;
        }
        starts = levels[from] <= bar || from == 0;
        if !starts {
            from = quiet(left.min(peak), peak);
        }
    }
    if !ends {
        // Halfway at most: the next word's moment is inside that word.
        to = quiet(peak, peak.max(peak.midpoint(right)));
    }
    let long = to.saturating_sub(from);
    let fits = (if whole { 18 } else { 12 }..=120).contains(&long);
    (long >= 4).then_some(Cut {
        from,
        to,
        clean: starts && ends && fits,
    })
}

/// The fillers among `words`, whose times are DTW's moments, in the sound
/// `levels` was made of. `voice` is how loud the talk in it is.
pub(crate) fn find(words: &[Word], levels: &[f32], voice: f32, lexicon: &Lexicon) -> Vec<Filler> {
    const CONTEXT: usize = 4;
    let frame = |seconds: f64| (seconds.max(0.0) * FRAMES) as usize;
    let say = |words: &[Word]| {
        words
            .iter()
            .map(|word| word.text.as_str())
            .collect::<Vec<_>>()
            .join(" ")
    };
    let mut found: Vec<Filler> = Vec::new();
    for (index, word) in words.iter().enumerate() {
        let Some(kind) = lexicon.kind(&word.text) else {
            continue;
        };
        let before = index.checked_sub(1).map(|i| frame(words[i].end));
        let after = words.get(index + 1).map(|next| frame(next.start));
        let Some(cut) = cut(levels, frame(word.start), before, after, kind, voice) else {
            continue;
        };
        let (start, end) = (cut.from as f64 / FRAMES, cut.to as f64 / FRAMES);
        // Two on one swell are one, said once.
        if found.last().is_some_and(|last| start < last.end) {
            continue;
        }
        found.push(Filler {
            start,
            end,
            text: word
                .text
                .trim_matches(|c: char| !c.is_alphanumeric())
                .to_owned(),
            before: say(&words[index.saturating_sub(CONTEXT)..index]),
            after: say(&words[index + 1..(index + 1 + CONTEXT).min(words.len())]),
            maybe: kind == Kind::Maybe,
            clean: cut.clean,
        });
    }
    found
}

/// One word heard, and the stretch of sound that is its own, in seconds
/// from the start of what was heard: from the quietest moment between it
/// and the word before to the quietest before the next. One after another
/// they cover the whole sound, so cutting a run of them cuts nothing else,
/// and a pause between two kept words keeps half of itself on each side.
#[derive(Clone, Debug, PartialEq)]
pub struct Said {
    /// Where its stretch starts.
    pub start: f64,
    /// Where its stretch ends.
    pub end: f64,
    /// The word, with the punctuation after it.
    pub text: String,
}

/// The stretches of `words`, whose times are DTW's moments, in the sound
/// `levels` was made of.
pub(crate) fn said(words: &[Word], levels: &[f32]) -> Vec<Said> {
    let frame = |seconds: f64| ((seconds.max(0.0) * FRAMES) as usize).min(levels.len());
    let mut edges = vec![0];
    for pair in words.windows(2) {
        let from = frame(pair[0].end);
        let to = frame(pair[1].start).max(from);
        let at = if to > from { quietest(levels, from, to) } else { from };
        let last = edges.last().copied().unwrap_or(0);
        edges.push(at.clamp(last, levels.len()));
    }
    let last = edges.last().copied().unwrap_or(0);
    edges.push(levels.len().max(last));
    words
        .iter()
        .zip(edges.windows(2))
        .map(|(word, edge)| Said {
            start: edge[0] as f64 / FRAMES,
            end: edge[1] as f64 / FRAMES,
            text: word.text.trim().to_owned(),
        })
        .collect()
}

/// The quietest single frame of `levels` in `[from, to]`.
fn lowest(levels: &[f32], from: usize, to: usize) -> usize {
    (from..=to.min(levels.len().saturating_sub(1)))
        .min_by(|&a, &b| levels[a].total_cmp(&levels[b]))
        .unwrap_or(from)
}

/// The one sound at or just before frame `at` - a filler the search did
/// not hear, pointed at by hand - as frames to cut from and to, and whether
/// the sound dips on both sides. None where nothing is said near it.
///
/// It is looked for 0.3 s back and 0.2 s on: a sound is stopped on just
/// after it is heard. It ends each side where it falls [`DIP`] under its
/// loudest, or at the quietest 0.4 s out when it runs into a word.
pub(crate) fn around(levels: &[f32], at: usize) -> Option<(usize, usize, bool)> {
    const BACK: usize = 30;
    const AHEAD: usize = 20;
    const REACH: usize = 80;
    let last = levels.len().checked_sub(1)?;
    let at = at.min(last);
    let loudest = levels.iter().copied().fold(f32::NEG_INFINITY, f32::max);
    let peak = (at.saturating_sub(BACK)..=(at + AHEAD).min(last))
        .max_by(|&a, &b| levels[a].total_cmp(&levels[b]))?;
    // Silence, or breath under talk that is far louder.
    if levels[peak] < -55.0 || levels[peak] < loudest - 30.0 {
        return None;
    }
    let bar = levels[peak] - DIP;
    let mut from = peak;
    while from > 0 && peak - from < REACH && levels[from] > bar {
        from -= 1;
    }
    let starts = levels[from] <= bar || from == 0;
    if !starts {
        from = lowest(levels, peak.saturating_sub(REACH / 2), peak);
    }
    let mut to = peak;
    while to < last && to - peak < REACH && levels[to] > bar {
        to += 1;
    }
    let ends = levels[to] <= bar || to == last;
    if !ends {
        to = lowest(levels, peak, peak + REACH / 2);
    }
    (to >= from + 4).then_some((from, to, starts && ends))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn word(text: &str, at: f64) -> Word {
        Word {
            start: at,
            end: at,
            text: text.to_owned(),
            confidence: 1.0,
            keyword: false,
        }
    }

    /// Levels of talk at -20 dB in `spans` of frames, and -70 between.
    fn talk(len: usize, spans: &[(usize, usize)]) -> Vec<f32> {
        (0..len)
            .map(|at| {
                if spans.iter().any(|&(from, to)| from <= at && at < to) {
                    -20.0
                } else {
                    -70.0
                }
            })
            .collect()
    }

    #[test]
    fn fillers_are_told_from_words() {
        for (text, filler) in [("Ehhh,", true), ("mmm...", true), ("ehm", true), ("el", false), ("m", false)] {
            assert_eq!(SPANISH.kind(text) == Some(Kind::Sound), filler, "{text}");
        }
        assert!(SPANISH.kind("Este").is_some_and(|kind| kind == Kind::Maybe));
        assert!(ENGLISH.kind("um,").is_some() && ENGLISH.kind("am").is_none());
    }

    #[test]
    fn a_filler_between_pauses_is_cut_at_them() {
        let levels = talk(300, &[(0, 60), (90, 125), (160, 300)]);
        let words = [word("bueno,", 0.5), word("eh,", 1.2), word("vamos", 1.9)];
        let found = find(&words, &levels, -20.0, &SPANISH);
        assert_eq!(found.len(), 1);
        assert!(found[0].clean && !found[0].maybe);
        assert!((found[0].start - 0.89).abs() < 0.02 && (found[0].end - 1.25).abs() < 0.02);
        assert_eq!((found[0].before.as_str(), found[0].after.as_str()), ("bueno,", "vamos"));
    }

    #[test]
    fn a_filler_run_into_its_neighbours_is_not_clean() {
        let levels = talk(300, &[(0, 300)]);
        let words = [word("bueno", 0.5), word("eh", 1.2), word("vamos", 1.9)];
        assert!(find(&words, &levels, -20.0, &SPANISH).iter().all(|f| !f.clean));
    }

    #[test]
    fn fillers_over_silence_are_not_heard() {
        let levels = talk(400, &[(0, 100)]);
        let words = [word("fin.", 0.8), word("eh,", 2.0), word("eh,", 2.5), word("eh", 3.0)];
        assert!(find(&words, &levels, -20.0, &SPANISH).is_empty());
    }

    #[test]
    fn este_keeps_both_its_halves() {
        // "es", the silence of the t, "te".
        let levels = talk(300, &[(0, 60), (90, 108), (113, 130), (170, 300)]);
        let words = [word("pues", 0.5), word("este", 1.25), word("vamos", 2.0)];
        let found = find(&words, &levels, -20.0, &SPANISH);
        assert!(found[0].maybe && found[0].clean, "{found:?}");
        assert!((found[0].start - 0.89).abs() < 0.02 && (found[0].end - 1.30).abs() < 0.02, "{found:?}");
    }

    #[test]
    fn said_words_cover_the_sound_end_to_end() {
        let levels = talk(300, &[(10, 60), (90, 125), (160, 290)]);
        let words = [word("bueno,", 0.3), word("eh,", 1.0), word("vamos", 2.0)];
        let said = said(&words, &levels);
        assert_eq!(said.len(), 3);
        assert_eq!(said[0].start, 0.0);
        assert_eq!(said[2].end, 3.0);
        assert!(said[0].end > 0.6 && said[0].end < 0.9, "{said:?}");
        assert!(said[1].end > 1.25 && said[1].end < 1.6, "{said:?}");
        assert!(said.windows(2).all(|pair| pair[0].end == pair[1].start));
    }

    #[test]
    fn a_sound_pointed_at_is_cut_at_its_dips() {
        let levels = talk(300, &[(0, 60), (90, 125), (160, 300)]);
        // Stopped just after hearing it.
        let (from, to, clean) = around(&levels, 135).expect("a sound");
        assert!(clean && (88..=90).contains(&from) && (125..=126).contains(&to), "{from} {to}");
        assert!(around(&talk(300, &[(0, 50)]), 200).is_none());
    }
}
