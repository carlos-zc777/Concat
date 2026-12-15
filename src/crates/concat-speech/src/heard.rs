// SPDX-License-Identifier: AGPL-3.0-or-later

//! What was already heard, so it is not heard again.
//!
//! Hearing a minute of talk takes a phone minutes. Cutting what was heard
//! leaves only sound that was in it, so the next question about the same
//! sound (the text after the fillers, an agent after a person) is answered
//! from here: each piece asked for is looked up in the pieces heard, and its
//! words are moved to where the piece stands now.

use std::collections::VecDeque;
use std::sync::Mutex;
use std::time::SystemTime;

use crate::fillers::{Filler, Said};
use crate::transcribe::Stretch;

/// How many hearings are kept.
const KEPT: usize = 8;
/// How far past a heard piece one may reach and still be in it, in seconds:
/// cuts land on frames, a rounding away from what was asked.
const EDGE: f64 = 0.05;

/// Which file it was: one written anew under the same name is another.
#[derive(Clone, Debug, PartialEq)]
struct Identity {
    length: u64,
    modified: Option<SystemTime>,
}

#[derive(Clone, Debug)]
struct Piece {
    stretch: Stretch,
    file: Identity,
    /// Where it starts in the sound it was heard in.
    offset: f64,
}

#[derive(Debug)]
struct Hearing {
    model: String,
    language: String,
    pieces: Vec<Piece>,
    fillers: Vec<Filler>,
    words: Vec<Said>,
}

/// The last hearings, newest last.
#[derive(Debug, Default)]
pub(crate) struct Heard {
    hearings: Mutex<VecDeque<Hearing>>,
}

fn pieces(stretches: &[Stretch]) -> Option<Vec<Piece>> {
    let mut offset = 0.0;
    stretches
        .iter()
        .filter(|stretch| stretch.window > 0.0)
        .map(|stretch| {
            let about = std::fs::metadata(&stretch.path).ok()?;
            let piece = Piece {
                stretch: stretch.clone(),
                file: Identity {
                    length: about.len(),
                    modified: about.modified().ok(),
                },
                offset,
            };
            offset += stretch.window;
            Some(piece)
        })
        .collect()
}

/// Whether `now` is sound that `then` had in it.
fn within(now: &Piece, then: &Piece) -> bool {
    let (a, b) = (&now.stretch, &then.stretch);
    a.path == b.path
        && a.audio_stream == b.audio_stream
        && now.file == then.file
        && a.source_start >= b.source_start - EDGE
        && a.source_start + a.window <= b.source_start + b.window + EDGE
}

/// The part of `start..end` inside `from..to`, where at least half of it is.
fn mostly(start: f64, end: f64, from: f64, to: f64) -> Option<(f64, f64)> {
    let (a, b) = (start.max(from), end.min(to));
    (b > a && b - a >= (end - start) / 2.0).then_some((a, b))
}

impl Hearing {
    fn answer(&self, asked: &[Piece]) -> Option<(Vec<Filler>, Vec<Said>)> {
        let (mut fillers, mut words) = (Vec::new(), Vec::new());
        for now in asked {
            let then = self.pieces.iter().find(|then| within(now, then))?;
            // The piece asked for, in the sound as it was heard.
            let from = then.offset + now.stretch.source_start - then.stretch.source_start;
            let to = from + now.stretch.window;
            let by = now.offset - from;
            for filler in &self.fillers {
                if let Some((start, end)) = mostly(filler.start, filler.end, from, to) {
                    fillers.push(Filler {
                        start: start + by,
                        end: end + by,
                        ..filler.clone()
                    });
                }
            }
            for word in &self.words {
                // A filler cut out leaves the quiet that was round it: the
                // word goes with its sound, however much quiet is left.
                let cut = self.fillers.iter().any(|filler| {
                    mostly(filler.start, filler.end, word.start, word.end).is_some()
                        && mostly(filler.start, filler.end, from, to).is_none()
                });
                if cut {
                    continue;
                }
                if let Some((start, end)) = mostly(word.start, word.end, from, to) {
                    words.push(Said {
                        start: start + by,
                        end: end + by,
                        text: word.text.clone(),
                    });
                }
            }
        }
        Some((fillers, words))
    }
}

impl Heard {
    /// What is said in `stretches`, when all of them were heard before with
    /// this model in this language.
    pub(crate) fn answer(
        &self,
        model: &str,
        language: &str,
        stretches: &[Stretch],
    ) -> Option<(Vec<Filler>, Vec<Said>)> {
        let asked = pieces(stretches)?;
        if asked.is_empty() {
            return None;
        }
        let hearings = self.hearings.lock().ok()?;
        hearings
            .iter()
            .rev()
            .filter(|hearing| hearing.model == model && hearing.language == language)
            .find_map(|hearing| hearing.answer(&asked))
    }

    /// Keeps what was heard in `stretches`.
    pub(crate) fn keep(
        &self,
        model: &str,
        language: &str,
        stretches: &[Stretch],
        fillers: &[Filler],
        words: &[Said],
    ) {
        let (Some(pieces), Ok(mut hearings)) = (pieces(stretches), self.hearings.lock()) else {
            return;
        };
        while hearings.len() >= KEPT {
            hearings.pop_front();
        }
        hearings.push_back(Hearing {
            model: model.to_owned(),
            language: language.to_owned(),
            pieces,
            fillers: fillers.to_vec(),
            words: words.to_vec(),
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn stretch(start: f64, window: f64) -> Stretch {
        Stretch {
            path: file!().rsplit('/').next().map_or_else(String::new, |name| {
                format!("{}/src/{name}", env!("CARGO_MANIFEST_DIR"))
            }),
            audio_stream: None,
            source_start: start,
            window,
        }
    }

    fn said(start: f64, end: f64, text: &str) -> Said {
        Said {
            start,
            end,
            text: text.to_owned(),
        }
    }

    #[test]
    fn what_is_left_after_a_cut_is_not_heard_again() {
        let heard = Heard::default();
        let filler = Filler {
            start: 1.3,
            end: 1.7,
            text: "eh".to_owned(),
            before: "hola".to_owned(),
            after: "mundo".to_owned(),
            maybe: false,
            clean: true,
        };
        let words = [
            said(0.0, 1.0, "hola"),
            said(1.0, 2.0, "eh"),
            said(2.0, 3.0, "mundo"),
        ];
        heard.keep("small", "es", &[stretch(5.0, 3.0)], &[filler], &words);
        let (fillers, words) = heard
            .answer("small", "es", &[stretch(5.0, 1.3), stretch(6.7, 1.3)])
            .expect("both pieces were heard");
        assert!(fillers.is_empty());
        assert_eq!(
            words.iter().map(|w| w.text.as_str()).collect::<Vec<_>>(),
            ["hola", "mundo"]
        );
        assert!((words[1].start - 1.6).abs() < 1e-9);
        assert!((words[1].end - 2.6).abs() < 1e-9);
    }

    #[test]
    fn what_was_not_heard_is_asked_for() {
        let heard = Heard::default();
        heard.keep("small", "es", &[stretch(5.0, 3.0)], &[], &[]);
        assert!(heard.answer("small", "es", &[stretch(4.0, 2.0)]).is_none());
        assert!(heard.answer("base", "es", &[stretch(5.0, 3.0)]).is_none());
        assert!(heard.answer("small", "en", &[stretch(5.0, 3.0)]).is_none());
    }
}
