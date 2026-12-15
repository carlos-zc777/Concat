// SPDX-License-Identifier: AGPL-3.0-or-later

//! `pauses_find` and `lane_cut`: where nobody speaks on a lane, and
//! stretches of a lane cut out with the gap closed.
//!
//! The words of `speech_hear` cannot say where a silence is: a word's
//! stretch takes in half the pause beside it. The API's `pauses.find` gives
//! the voice detector's own answer, a clip at a time; here a lane's clips
//! are heard one after another and the silences put on the timeline, with
//! the same margins as the app's Silences panel.
//!
//! Cutting many stretches by hand takes a split, a trim and a new time for
//! everything behind it, over and over. `lane_cut` takes them all at the
//! times they have now and makes one undoable step of them.

use std::collections::BTreeMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

use concat_api::{ApiError, Request};
use serde_json::{Value, json};

use crate::backend::Backend;
use crate::hear::{Piece, lane};
use crate::summary;

/// How long one call waits before it hands the job back.
const PATIENCE: Duration = Duration::from_secs(40);
/// How many searches are remembered.
const REMEMBERED: usize = 8;
/// Silence left beside the speech, so no word loses its first or last sound.
const AIR: f64 = 0.12;
/// How long a silence is to count, when not told.
const LONGER_THAN: f64 = 0.5;

/// A search under way: the clips as they were when it started.
struct Search {
    clips: Vec<(String, Piece)>,
    /// What each clip heard so far came to; `None` for one that failed.
    heard: Vec<Option<Vec<(f64, f64)>>>,
    /// The API's job for the clip being heard.
    running: Option<String>,
    unsure: bool,
    trouble: Option<String>,
    fps: f64,
    longer_than: f64,
}

/// The searches under way, by the job an agent was given.
static SEARCHES: Mutex<BTreeMap<String, Search>> = Mutex::new(BTreeMap::new());

/// `pauses_find`'s arguments.
pub(crate) fn find_schema() -> Value {
    json!({
        "type": "object",
        "properties": {
            "path": { "type": "string", "description": "The project folder." },
            "trackId": { "type": ["string", "null"], "default": null, "description": "The lane to hear; the one with the most sound when absent." },
            "longerThan": { "type": "number", "minimum": 0.2, "default": LONGER_THAN, "description": "Seconds a silence has to last to count." },
            "job": { "type": ["string", "null"], "default": null, "description": "A search already started: goes on with it instead of starting another." },
        },
        "required": ["path"],
    })
}

/// `lane_cut`'s arguments.
pub(crate) fn cut_schema() -> Value {
    json!({
        "type": "object",
        "properties": {
            "path": { "type": "string", "description": "The project folder." },
            "trackId": { "type": "string", "description": "The lane to cut." },
            "ranges": {
                "type": "array",
                "minItems": 1,
                "items": { "type": "array", "items": { "type": "number" }, "minItems": 2, "maxItems": 2 },
                "description": "The stretches to take out, each [start, end] in seconds on the timeline as it is now.",
            },
        },
        "required": ["path", "trackId", "ranges"],
    })
}

fn text<'a>(arguments: &'a Value, key: &str) -> Result<&'a str, ApiError> {
    arguments
        .get(key)
        .and_then(Value::as_str)
        .ok_or_else(|| ApiError::invalid(format!("invalid arguments: missing field `{key}`")))
}

fn project(path: &str, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    Ok(summary::view(&backend.call(Request::ProjectGet {
        path: path.to_owned(),
    })?))
}

fn fps(view: &Value) -> f64 {
    view["project"]["fps"]
        .as_f64()
        .filter(|fps| *fps > 0.0)
        .unwrap_or(30.0)
}

/// Starts a search, or goes on with one, and answers with the silences or
/// with the job still running.
pub(crate) fn find(arguments: &Value, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let path = text(arguments, "path")?;
    let (mut job, mut search) = match arguments.get("job").and_then(Value::as_str) {
        Some(job) => {
            let search = SEARCHES
                .lock()
                .ok()
                .and_then(|mut searches| searches.remove(job))
                .ok_or_else(|| ApiError::invalid(format!("no search {job} was started here")))?;
            (Some(job.to_owned()), search)
        }
        None => {
            let view = project(path, backend)?;
            let (ids, pieces) = lane(&view, arguments.get("trackId").and_then(Value::as_str))?;
            let search = Search {
                clips: ids.into_iter().zip(pieces).collect(),
                heard: Vec::new(),
                running: None,
                unsure: false,
                trouble: None,
                fps: fps(&view),
                longer_than: arguments
                    .get("longerThan")
                    .and_then(Value::as_f64)
                    .unwrap_or(LONGER_THAN)
                    .max(0.2),
            };
            (None, search)
        }
    };
    let until = Instant::now() + PATIENCE;
    while search.heard.len() < search.clips.len() {
        let running = match search.running.clone() {
            Some(running) => running,
            None => {
                let started = backend.call(Request::PausesFind {
                    path: path.to_owned(),
                    clip_id: search.clips[search.heard.len()].0.clone(),
                });
                match started.map(|reply| reply["job"].as_str().map(str::to_owned)) {
                    Ok(Some(running)) => running,
                    Ok(None) => return Err(ApiError::failed("the search did not start")),
                    Err(error) => {
                        search.trouble = Some(error.message);
                        search.heard.push(None);
                        continue;
                    }
                }
            }
        };
        search.running = Some(running.clone());
        let job = job.get_or_insert_with(|| running.clone()).clone();
        let left = until.saturating_duration_since(Instant::now());
        let Some(event) = backend.wait_event(&running, left)? else {
            let (done, total) = (search.heard.len(), search.clips.len());
            if let Ok(mut searches) = SEARCHES.lock() {
                while searches.len() >= REMEMBERED {
                    searches.pop_first();
                }
                searches.insert(job.clone(), search);
            }
            return Ok(json!({
                "state": "running",
                "job": job,
                "clipsHeard": done,
                "clips": total,
                "note": "still listening: call pauses_find again with this job",
            }));
        };
        search.running = None;
        if event.get("error").is_some() {
            search.trouble = event["error"]["message"].as_str().map(str::to_owned);
            search.heard.push(None);
            continue;
        }
        search.unsure |= event["unsure"] == true;
        let spans = event["speech"].as_array().into_iter().flatten();
        search.heard.push(Some(
            spans
                .filter_map(|span| Some((span["start"].as_f64()?, span["end"].as_f64()?)))
                .collect(),
        ));
    }
    if search.heard.iter().all(Option::is_none) {
        return Err(ApiError::failed(
            search
                .trouble
                .unwrap_or_else(|| "the sound could not be heard".to_owned()),
        ));
    }
    let mut pauses = Vec::new();
    let mut voiceless = Vec::new();
    let mut unheard = Vec::new();
    for ((id, piece), heard) in search.clips.iter().zip(&search.heard) {
        match heard {
            None => unheard.push(id),
            Some(speech) if speech.is_empty() => voiceless.push(id),
            Some(speech) => {
                pauses.extend(silences(speech, piece, search.fps, search.longer_than));
            }
        }
    }
    let round = |seconds: f64| (seconds * 1e4).round() / 1e4;
    let total = pauses.iter().fold(0.0, |sum, (start, end)| sum + end - start);
    Ok(json!({
        "state": "done",
        "pauses": pauses.iter().map(|(start, end)| json!([round(*start), round(*end)])).collect::<Vec<_>>(),
        "seconds": round(total),
        "clipsWithoutSpeech": voiceless,
        "clipsNotHeard": unheard,
        "unsure": search.unsure,
        "note": "each pause is [start, end] in seconds on the timeline, with a margin left beside the words: give the ones to take out to lane_cut. `unsure` means music or noise may have hidden speech: check before cutting.",
    }))
}

/// The silences of one clip, on the timeline and on its frames: what the
/// app's `pausesOf` finds. `speech` is in seconds into the clip's sound.
fn silences(speech: &[(f64, f64)], piece: &Piece, fps: f64, longer_than: f64) -> Vec<(f64, f64)> {
    let mut out = Vec::new();
    if piece.speed <= 0.0 {
        return out;
    }
    let inside = |seconds: f64| (seconds / piece.speed).clamp(0.0, piece.duration);
    let mut from = 0.0_f64;
    for span in speech.iter().map(Some).chain([None]) {
        let to = span.map_or(piece.duration, |(start, _)| inside(*start));
        if to - from >= longer_than {
            let head = if from <= 0.0 {
                piece.start
            } else {
                ((piece.start + from + AIR) * fps - 1e-6).ceil() / fps
            };
            let tail = match span {
                None => piece.start + piece.duration,
                Some(_) => ((piece.start + to - AIR) * fps + 1e-6).floor() / fps,
            };
            if tail - head >= 2.0 / fps {
                out.push((head, tail));
            }
        }
        if let Some((_, end)) = span {
            from = from.max(inside(*end));
        }
    }
    out
}

/// Cuts stretches out of a lane as one undoable step; the request that
/// does it.
pub(crate) fn cut(arguments: &Value, backend: &mut dyn Backend) -> Result<Request, ApiError> {
    let path = text(arguments, "path")?;
    let track = text(arguments, "trackId")?;
    let ranges = arguments
        .get("ranges")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .map(|range| {
            let (start, end) = (range[0].as_f64(), range[1].as_f64());
            match (start, end) {
                (Some(start), Some(end)) if end > start => Ok((start, end)),
                _ => Err(ApiError::invalid(
                    "invalid arguments: a range is [start, end] in seconds, the end after the start",
                )),
            }
        })
        .collect::<Result<Vec<_>, _>>()?;
    let view = project(path, backend)?;
    let mut clips: Vec<(String, f64, f64)> = view["timeline"]["clips"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|clip| clip["track"] == track && clip["kind"] != "transition")
        .filter_map(|clip| {
            let start = clip["start"].as_f64()?;
            Some((
                clip["id"].as_str()?.to_owned(),
                start,
                start + clip["duration"].as_f64()?,
            ))
        })
        .collect();
    clips.sort_by(|a, b| a.1.total_cmp(&b.1));
    let commands = cuts(&clips, ranges, 1.0 / fps(&view));
    if commands.is_empty() {
        return Err(ApiError::invalid(
            "no clip on that lane lies in those ranges: read timeline_read for where they are now",
        ));
    }
    serde_json::from_value(json!({
        "method": "edit.apply",
        "path": path,
        "command": { "op": "batch", "commands": commands },
    }))
    .map_err(|error| ApiError::invalid(format!("invalid arguments: {error}")))
}

/// The edits that take `ranges` out of `clips` (id, start, end; in order).
/// The last goes first, so the others' times still hold and the part left
/// at the front of a clip keeps its id.
fn cuts(clips: &[(String, f64, f64)], mut ranges: Vec<(f64, f64)>, frame: f64) -> Vec<Value> {
    ranges.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut merged: Vec<(f64, f64)> = Vec::new();
    for (start, end) in ranges {
        match merged.last_mut() {
            Some(last) if start <= last.1 => last.1 = last.1.max(end),
            _ => merged.push((start, end)),
        }
    }
    let mut commands = Vec::new();
    for (id, from, to) in clips.iter().rev() {
        // What is left of the clip behind the cuts made so far.
        let mut to = *to;
        for (start, end) in merged.iter().rev() {
            let (mut start, mut end) = (start.max(*from), end.min(to));
            // A sliver under a frame is not worth a clip of its own.
            if start - from < frame {
                start = *from;
            }
            if to - end < frame {
                end = to;
            }
            if end - start < frame / 2.0 {
                continue;
            }
            match (start <= *from, end >= to) {
                (true, true) => {
                    commands.push(json!({ "op": "removeClips", "clipIds": [id], "ripple": true }));
                }
                (true, false) => commands.push(json!({ "op": "trimClip", "clipId": id, "edge": "start", "delta": end - start, "ripple": true })),
                (false, at_end) => {
                    if !at_end {
                        commands.push(json!({ "op": "splitClips", "clipIds": [id], "time": end }));
                    }
                    commands.push(json!({ "op": "trimClip", "clipId": id, "edge": "end", "delta": start - end, "ripple": true }));
                }
            }
            to = start;
        }
    }
    commands
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn silences_keep_a_margin_beside_the_words() {
        let piece = Piece { start: 10.0, duration: 6.0, speed: 1.0 };
        let found = silences(&[(1.0, 2.0), (4.0, 5.0)], &piece, 30.0, 0.5);
        assert_eq!(found.len(), 3);
        assert_eq!(found[0].0, 10.0);
        assert!(found[1].0 >= 12.12 && found[1].1 <= 13.88);
        assert_eq!(found[2].1, 16.0);
    }

    #[test]
    fn cuts_go_from_the_last_to_the_first() {
        let clips = [("a".to_owned(), 0.0, 10.0), ("b".to_owned(), 10.0, 12.0)];
        let made = cuts(&clips, vec![(0.0, 1.0), (4.0, 5.0), (9.0, 12.0)], 1.0 / 30.0);
        let ops: Vec<_> = made
            .iter()
            .map(|command| command["op"].as_str().unwrap_or_default())
            .collect();
        assert_eq!(ops, ["removeClips", "trimClip", "splitClips", "trimClip", "trimClip"]);
        assert_eq!(made[2]["time"], 5.0);
        assert_eq!(made[4]["edge"], "start");
    }
}
