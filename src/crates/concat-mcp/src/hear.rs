// SPDX-License-Identifier: AGPL-3.0-or-later

//! `speech_hear`: what is said on a lane, word by word, at its seconds on
//! the timeline.
//!
//! An agent that edits talk has to know what is said: to caption it, to
//! title its subjects, to cut a sentence. The words come from the API's
//! `fillers.find`, which hears a lane's clips as one sound and gives every
//! word its stretch; here they are put back on the timeline, through each
//! clip's start and speed.
//!
//! Hearing takes longer than a client waits for one reply, so a call waits
//! a while and then hands back the job, to be called again with.

use std::collections::BTreeMap;
use std::sync::Mutex;
use std::time::Duration;

use concat_api::{ApiError, ErrorCode, Request};
use serde_json::{Value, json};

use crate::backend::Backend;
use crate::summary;

/// How long one call waits before it hands the job back.
const PATIENCE: Duration = Duration::from_secs(40);
/// The models that time their words, the better first.
const MODELS: [&str; 2] = ["small", "base"];
/// How many jobs' lanes are remembered.
const REMEMBERED: usize = 8;

/// One clip of the lane, as it was when it was heard.
#[derive(Clone, Debug, PartialEq)]
pub(crate) struct Piece {
    pub(crate) start: f64,
    pub(crate) duration: f64,
    pub(crate) speed: f64,
}

/// The lanes being heard, by job: a lane edited meanwhile does not move the
/// words of the one that was heard.
static LANES: Mutex<BTreeMap<String, (String, Vec<Piece>)>> = Mutex::new(BTreeMap::new());

/// One word heard: where it starts and ends on the timeline, and what it is.
pub(crate) type Word = (f64, f64, String);

/// What was last heard in each project: the lane as it was then, and its
/// words. `short_make` cuts on them, while the lane has not moved.
static HEARD: Mutex<BTreeMap<String, (Vec<Piece>, Vec<Word>)>> = Mutex::new(BTreeMap::new());

/// The words last heard in `path`, if its lane is still `pieces`.
pub(crate) fn heard(path: &str, pieces: &[Piece]) -> Option<Vec<Word>> {
    let heard = HEARD.lock().ok()?;
    let (then, words) = heard.get(path)?;
    let same = then.len() == pieces.len()
        && then.iter().zip(pieces).all(|(a, b)| {
            (a.start - b.start).abs() < 1e-3
                && (a.duration - b.duration).abs() < 1e-3
                && (a.speed - b.speed).abs() < 1e-6
        });
    same.then(|| words.clone())
}

/// The tool's arguments.
pub(crate) fn schema() -> Value {
    json!({
        "type": "object",
        "properties": {
            "path": { "type": "string", "description": "The project folder." },
            "language": { "type": "string", "enum": ["es", "en"], "description": "The language spoken. Needed to start." },
            "trackId": { "type": ["string", "null"], "default": null, "description": "The lane to hear; the one with the most sound when absent." },
            "job": { "type": ["string", "null"], "default": null, "description": "A hearing already started: waits for it instead of starting another." },
        },
        "required": ["path"],
    })
}

/// Starts hearing, or goes on waiting for a job, and answers with the words
/// or with the job still running.
pub(crate) fn hear(arguments: &Value, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let text = |key: &str| arguments.get(key).and_then(Value::as_str);
    let path =
        text("path").ok_or_else(|| ApiError::invalid("invalid arguments: missing field `path`"))?;
    let job = match text("job") {
        Some(job) => job.to_owned(),
        None => {
            let language = text("language").ok_or_else(|| {
                ApiError::invalid("invalid arguments: `language` is \"es\" or \"en\"")
            })?;
            start(path, language, text("trackId"), backend)?
        }
    };
    let Some(event) = backend.wait_event(&job, PATIENCE)? else {
        return Ok(json!({
            "state": "running",
            "job": job,
            "note": "still hearing: call speech_hear again with this job",
        }));
    };
    let (heard_in, pieces) = LANES
        .lock()
        .ok()
        .and_then(|mut lanes| lanes.remove(&job))
        .ok_or_else(|| ApiError::invalid(format!("no hearing {job} was started here")))?;
    if let Some(error) = event.get("error") {
        return Err(ApiError::new(
            error
                .get("code")
                .cloned()
                .and_then(|code| serde_json::from_value::<ErrorCode>(code).ok())
                .unwrap_or(ErrorCode::Failed),
            error
                .get("message")
                .and_then(Value::as_str)
                .unwrap_or("the sound could not be heard"),
        ));
    }
    let placed = |key: &str| -> Vec<Value> {
        event
            .get(key)
            .and_then(Value::as_array)
            .into_iter()
            .flatten()
            .filter_map(|word| {
                let from = on_timeline(&pieces, word.get("start")?.as_f64()?, false)?;
                let to = on_timeline(&pieces, word.get("end")?.as_f64()?, true)?;
                let round = |seconds: f64| (seconds * 100.0).round() / 100.0;
                Some(json!([round(from), round(to), word.get("text")?.as_str()?]))
            })
            .collect()
    };
    let words = placed("words");
    let kept: Vec<Word> = words
        .iter()
        .filter_map(|word| {
            Some((
                word[0].as_f64()?,
                word[1].as_f64()?,
                word[2].as_str()?.to_owned(),
            ))
        })
        .collect();
    if let Ok(mut heard) = HEARD.lock() {
        while heard.len() >= REMEMBERED && !heard.contains_key(&heard_in) {
            heard.pop_first();
        }
        heard.insert(heard_in, (pieces.clone(), kept));
    }
    Ok(json!({
        "state": "done",
        "words": words,
        "fillers": placed("fillers"),
        "note": "each is [start, end, text], in seconds on the timeline; a word's stretch takes in half the pause on each side of it",
    }))
}

/// Starts hearing a lane; the job.
fn start(
    path: &str,
    language: &str,
    track: Option<&str>,
    backend: &mut dyn Backend,
) -> Result<String, ApiError> {
    let view = summary::view(&backend.call(Request::ProjectGet {
        path: path.to_owned(),
    })?);
    let (ids, pieces) = lane(&view, track)?;
    let models = backend.call(Request::ModelsList)?;
    let ready = |id: &str| {
        models
            .get("transcribers")
            .and_then(Value::as_array)
            .is_some_and(|models| {
                models
                    .iter()
                    .any(|model| model["id"] == id && model["downloaded"] == true)
            })
    };
    let model = MODELS.into_iter().find(|id| ready(id)).ok_or_else(|| {
        ApiError::failed(
            "no speech model that times its words is downloaded: download \"small\" or \"base\" (several languages) in Settings",
        )
    })?;
    let mut ids = ids.into_iter();
    let first = ids.next().unwrap_or_default();
    let started = backend.call(Request::FillersFind {
        path: path.to_owned(),
        clip_id: first,
        model: model.to_owned(),
        language: language.to_owned(),
        then: ids.collect(),
        words: None,
        translate: false,
    })?;
    let job = started
        .get("job")
        .and_then(Value::as_str)
        .ok_or_else(|| ApiError::failed("the hearing did not start"))?
        .to_owned();
    if let Ok(mut lanes) = LANES.lock() {
        while lanes.len() >= REMEMBERED {
            lanes.pop_first();
        }
        lanes.insert(job.clone(), (path.to_owned(), pieces));
    }
    Ok(job)
}

/// The clips with sound on `track`, or on the lane with the most of it, in
/// order: their ids, and where each lies.
pub(crate) fn lane(
    view: &Value,
    track: Option<&str>,
) -> Result<(Vec<String>, Vec<Piece>), ApiError> {
    let sounding = |clip: &&Value| {
        // A summary says a media item has sound, and is silent when not.
        let heard = || {
            view["media"]
                .as_array()
                .into_iter()
                .flatten()
                .any(|media| media["id"] == clip["media"] && media["hasAudio"] == true)
        };
        match clip["kind"].as_str() {
            Some("audio") => true,
            Some("video") => heard(),
            _ => false,
        }
    };
    let clips: Vec<&Value> = view["timeline"]["clips"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(sounding)
        .collect();
    let length = |track: &str| -> f64 {
        clips
            .iter()
            .filter(|clip| clip["track"] == track)
            .filter_map(|clip| clip["duration"].as_f64())
            .sum()
    };
    let track = match track {
        Some(track) => track,
        None => clips
            .iter()
            .filter_map(|clip| clip["track"].as_str())
            .max_by(|a, b| length(a).total_cmp(&length(b)))
            .unwrap_or_default(),
    };
    let mut heard: Vec<(String, Piece)> = clips
        .iter()
        .filter(|clip| clip["track"] == track)
        .filter_map(|clip| {
            Some((
                clip["id"].as_str()?.to_owned(),
                Piece {
                    start: clip["start"].as_f64()?,
                    duration: clip["duration"].as_f64()?,
                    speed: clip["speed"].as_f64().unwrap_or(1.0),
                },
            ))
        })
        .collect();
    if heard.is_empty() {
        return Err(ApiError::invalid("there is no clip with sound to hear"));
    }
    heard.sort_by(|a, b| a.1.start.total_cmp(&b.1.start));
    Ok(heard.into_iter().unzip())
}

/// `seconds` into the lane's sound, on the timeline. On the seam between two
/// clips it is the earlier's end for an `ending`, the later's start if not.
fn on_timeline(pieces: &[Piece], seconds: f64, ending: bool) -> Option<f64> {
    const EDGE: f64 = 1e-6;
    let mut offset = 0.0;
    for piece in pieces {
        let length = piece.duration * piece.speed;
        let inside = seconds - offset;
        let here = if ending {
            inside <= length + EDGE
        } else {
            inside < length - EDGE
        };
        if here && piece.speed > 0.0 {
            return Some(piece.start + (inside / piece.speed).clamp(0.0, piece.duration));
        }
        offset += length;
    }
    pieces.last().map(|piece| piece.start + piece.duration)
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Phone;

    impl Backend for Phone {
        fn call(&mut self, request: Request) -> Result<Value, ApiError> {
            Ok(match request {
                Request::ModelsList => {
                    json!({ "transcribers": [{ "id": "base", "downloaded": true }] })
                }
                _ => json!({ "job": "never" }),
            })
        }

        fn describe(&self) -> Value {
            json!({ "mode": "test" })
        }
    }

    #[test]
    fn a_seam_belongs_to_both_its_clips() {
        let pieces = [
            Piece {
                start: 1.0,
                duration: 2.0,
                speed: 1.0,
            },
            Piece {
                start: 10.0,
                duration: 1.0,
                speed: 2.0,
            },
        ];
        assert_eq!(on_timeline(&pieces, 2.0, true), Some(3.0));
        assert_eq!(on_timeline(&pieces, 2.0, false), Some(10.0));
        assert_eq!(on_timeline(&pieces, 3.0, false), Some(10.5));
    }

    #[test]
    fn the_lane_with_the_most_sound_is_heard_in_order() {
        let view = json!({
            "media": [{ "id": "m1", "hasAudio": true }, { "id": "m2" }],
            "timeline": { "clips": [
                { "id": "b", "kind": "video", "media": "m1", "track": "t1", "start": 2.0, "duration": 3.0 },
                { "id": "a", "kind": "video", "media": "m1", "track": "t1", "start": 0.0, "duration": 2.0 },
                { "id": "c", "kind": "video", "media": "m2", "track": "t2", "start": 0.0, "duration": 60.0 },
                { "id": "d", "kind": "text", "track": "t3", "start": 0.0, "duration": 60.0 },
            ] },
        });
        let (ids, pieces) = lane(&view, None).expect("a lane");
        assert_eq!(ids, ["a", "b"]);
        assert_eq!(pieces[1].start, 2.0);
    }

    #[test]
    fn a_language_is_asked_for() {
        assert!(hear(&json!({ "path": "/p" }), &mut Phone).is_err());
    }
}
