// SPDX-License-Identifier: AGPL-3.0-or-later

//! `voice_clean`, `reframe`, `covers_find` and `short_make`: what an edit
//! can do by itself, for an agent to ask for in one call.
//!
//! Each starts a job of the API's and, when it ends, lays on the clips what
//! it found. A call that runs out of patience gives the job back and is
//! asked again with it; what is still to be done then is remembered here.

use std::collections::BTreeMap;
use std::sync::Mutex;
use std::time::Duration;

use concat_api::{ApiError, Request};
use serde_json::{Value, json};

use crate::backend::Backend;
use crate::summary;

/// How long one call waits before it hands the job back.
const PATIENCE: Duration = Duration::from_secs(40);
/// How many jobs are remembered.
const REMEMBERED: usize = 8;
/// How much of the noise stays when nobody says.
const KEEP: f64 = 0.1;
/// How a camera sets off and stops.
const SOFT: [f64; 4] = [0.42, 0.0, 0.58, 1.0];
/// The frames on offer.
const SHAPES: [(&str, u32, u32); 5] = [
    ("9:16", 1080, 1920),
    ("16:9", 1920, 1080),
    ("1:1", 1080, 1080),
    ("4:5", 1080, 1350),
    ("3:4", 1080, 1440),
];

/// The tools of this file.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Auto {
    /// `voice_clean`.
    Voice,
    /// `reframe`.
    Reframe,
    /// `covers_find`.
    Covers,
    /// `short_make`.
    Short,
}

/// The jobs under way: the tool and the project each is for.
static JOBS: Mutex<BTreeMap<String, (Auto, String)>> = Mutex::new(BTreeMap::new());

/// What each Short being made was cut on, by its project: said when done.
static CUT: Mutex<BTreeMap<String, Value>> = Mutex::new(BTreeMap::new());

/// How far a Short's start goes back to the start of its sentence, at
/// most; further, it goes on to the next one.
const BACK: f64 = 8.0;
/// How far a Short's end goes on to the end of its sentence, at most;
/// further, it goes back to the one before.
const ON: f64 = 20.0;
/// The longest a Short may be: YouTube's three minutes.
const LONGEST: f64 = 180.0;
/// The shortest a Short is cut down to when its end goes back.
const SHORTEST: f64 = 5.0;
/// Words said back from a Short's start and end.
const SAID: usize = 8;

/// A tool's arguments.
pub(crate) fn schema(what: Auto) -> Value {
    let shapes: Vec<&str> = SHAPES.iter().map(|shape| shape.0).collect();
    let clips = |about: &str| json!({ "type": "array", "items": { "type": "string" }, "default": [], "description": about });
    let mut fields = json!({
        "path": { "type": "string", "description": "The project folder." },
        "job": { "type": ["string", "null"], "default": null, "description": "One already started: waits for it instead of starting another. The rest is then not needed." },
    });
    match what {
        Auto::Voice => {
            fields["clipIds"] = clips("The video or sound clips in which someone speaks.");
            fields["keep"] = json!({ "type": "number", "minimum": 0, "maximum": 1, "default": KEEP, "description": "How much of the noise stays, 0 to 1." });
            fields["remove"] = json!({ "type": "boolean", "default": false, "description": "True brings the sound back as it was recorded." });
        }
        Auto::Reframe => {
            fields["shape"] = json!({ "type": ["string", "null"], "enum": or_null(&shapes), "default": null, "description": "The new frame; as it is when absent." });
            fields["clipIds"] =
                clips("The clips to make fill the frame; those of the main lane when empty.");
        }
        Auto::Covers => {
            fields["count"] = json!({ "type": "integer", "minimum": 1, "maximum": 12, "default": 6, "description": "How many." });
        }
        Auto::Short => {
            fields["name"] = json!({ "type": "string", "description": "The new project's name, in the person's language: what the Short is about." });
            fields["start"] = json!({ "type": "number", "minimum": 0, "description": "Where the stretch starts, in seconds on the timeline." });
            fields["end"] =
                json!({ "type": "number", "minimum": 0.5, "description": "Where it ends." });
            fields["shape"] = json!({ "type": "string", "enum": shapes, "default": "9:16", "description": "Its frame." });
        }
    }
    json!({ "type": "object", "properties": fields, "required": ["path"] })
}

/// `words`, or nothing.
fn or_null(words: &[&str]) -> Vec<Value> {
    words
        .iter()
        .map(|word| Value::from(*word))
        .chain([Value::Null])
        .collect()
}

fn list(arguments: &Value, key: &str) -> Result<Vec<String>, ApiError> {
    match arguments.get(key) {
        None | Some(Value::Null) => Ok(Vec::new()),
        Some(value) => serde_json::from_value(value.clone()).map_err(|_| {
            ApiError::invalid(format!("invalid arguments: `{key}` is a list of clip ids"))
        }),
    }
}

fn text<'a>(arguments: &'a Value, key: &str) -> Result<&'a str, ApiError> {
    arguments
        .get(key)
        .and_then(Value::as_str)
        .ok_or_else(|| ApiError::invalid(format!("invalid arguments: missing field `{key}`")))
}

fn ask(backend: &mut dyn Backend, request: Value) -> Result<Value, ApiError> {
    let request: Request = serde_json::from_value(request)
        .map_err(|error| ApiError::failed(format!("the request did not read: {error}")))?;
    backend.call(request)
}

fn batch(path: &str, commands: &[Value], backend: &mut dyn Backend) -> Result<(), ApiError> {
    if !commands.is_empty() {
        ask(
            backend,
            json!({ "method": "edit.apply", "path": path, "command": { "op": "batch", "commands": commands } }),
        )?;
    }
    Ok(())
}

/// Starts the tool's job, or waits for one, and finishes what it was for.
pub(crate) fn auto(
    what: Auto,
    arguments: &Value,
    backend: &mut dyn Backend,
) -> Result<Value, ApiError> {
    let (job, path) = match arguments.get("job").and_then(Value::as_str) {
        Some(job) => {
            let known = JOBS.lock().ok().and_then(|jobs| jobs.get(job).cloned());
            match known {
                Some((whose, path)) if whose == what => (job.to_owned(), path),
                _ => return Err(ApiError::invalid(format!("no job {job} was started here"))),
            }
        }
        None => match start(what, arguments, backend)? {
            Some(started) => started,
            None => return Ok(json!({ "state": "done" })),
        },
    };
    let Some(event) = backend.wait_event(&job, PATIENCE)? else {
        if let Ok(mut jobs) = JOBS.lock() {
            while jobs.len() >= REMEMBERED {
                jobs.pop_first();
            }
            jobs.insert(job.clone(), (what, path));
        }
        let status =
            ask(backend, json!({ "method": "export.status", "job": job })).unwrap_or_default();
        return Ok(json!({
            "state": "running",
            "job": job,
            "stage": status["stage"],
            "fraction": status["fraction"],
            "note": "still at it: call the same tool again with this job",
        }));
    };
    if let Ok(mut jobs) = JOBS.lock() {
        jobs.remove(&job);
    }
    if event.get("error").is_some() {
        return Err(ApiError::failed(
            event["error"]["message"]
                .as_str()
                .unwrap_or("it did not work"),
        ));
    }
    match what {
        Auto::Voice => Ok(json!({
            "state": "done",
            "note": "the clips play with the noise down; you cannot hear it: have the person listen",
        })),
        Auto::Covers => Ok(json!({ "state": "done", "covers": event["covers"] })),
        Auto::Reframe => {
            let nobody = lay(&path, &event, backend)?;
            Ok(json!({ "state": "done", "nobody": nobody }))
        }
        Auto::Short => {
            let nobody = lay(&path, &event, backend)?;
            let cut = CUT
                .lock()
                .ok()
                .and_then(|mut cut| cut.remove(&path))
                .unwrap_or_default();
            ask(
                backend,
                json!({ "method": "project.close", "path": path, "save": true }),
            )?;
            // Opened once more, so the list of projects knows its new shape.
            ask(backend, json!({ "method": "project.open", "path": path }))?;
            ask(backend, json!({ "method": "project.close", "path": path }))?;
            let mut done = json!({
                "state": "done",
                "project": path,
                "nobody": nobody,
                "note": "the person finds it in the app's list of projects; open it with project_open to go on with it",
            });
            if let (Some(done), Some(cut)) = (done.as_object_mut(), cut.as_object()) {
                done.extend(cut.clone());
            }
            Ok(done)
        }
    }
}

/// The job and the project it is for; none when there is nothing to wait for.
fn start(
    what: Auto,
    arguments: &Value,
    backend: &mut dyn Backend,
) -> Result<Option<(String, String)>, ApiError> {
    let path = text(arguments, "path")?.to_owned();
    let (request, path) = match what {
        Auto::Voice => {
            let ids = list(arguments, "clipIds")?;
            if ids.is_empty() {
                return Err(ApiError::invalid(
                    "invalid arguments: `clipIds` names no clip",
                ));
            }
            let back = arguments
                .get("remove")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            let keep = arguments
                .get("keep")
                .and_then(Value::as_f64)
                .unwrap_or(KEEP)
                .clamp(0.0, 1.0);
            let voice = if back {
                Value::Null
            } else {
                json!({ "kind": "speech", "voice": 1.0, "background": keep })
            };
            let commands: Vec<Value> = ids
                .iter()
                .map(|id| json!({ "op": "setClipVoice", "clipId": id, "voice": voice }))
                .collect();
            batch(&path, &commands, backend)?;
            if back {
                return Ok(None);
            }
            (json!({ "method": "voice.clean", "path": path }), path)
        }
        Auto::Covers => {
            let count = arguments.get("count").and_then(Value::as_u64).unwrap_or(6);
            (
                json!({ "method": "cover.find", "path": path, "count": count }),
                path,
            )
        }
        Auto::Reframe => {
            shape(
                &path,
                arguments.get("shape").and_then(Value::as_str),
                backend,
            )?;
            let ids = list(arguments, "clipIds")?;
            (follow(&path, ids, backend)?, path)
        }
        Auto::Short => {
            let number = |key: &str| {
                arguments.get(key).and_then(Value::as_f64).ok_or_else(|| {
                    ApiError::invalid(format!("invalid arguments: missing field `{key}`"))
                })
            };
            let (asked_from, asked_to) = (number("start")?, number("end")?);
            let view = summary::view(&ask(
                backend,
                json!({ "method": "project.get", "path": path }),
            )?);
            let words = crate::hear::lane(&view, None)
                .ok()
                .and_then(|(_, pieces)| crate::hear::heard(&path, &pieces));
            let (from, to, cut) = match words
                .as_deref()
                .and_then(|words| sentences(words, asked_from, asked_to))
            {
                Some(snap) => (
                    snap.start,
                    snap.end,
                    json!({
                        "start": snap.start,
                        "end": snap.end,
                        "moved": (snap.start - asked_from).abs() > 0.05 || (snap.end - asked_to).abs() > 0.05,
                        "opens": snap.opens,
                        "closes": snap.closes,
                        "cutNote": "start and end were moved to whole sentences: read `opens` and `closes`; if the idea is still unfinished, make it again with a later end",
                    }),
                ),
                None => (
                    asked_from,
                    asked_to,
                    json!({
                        "cutNote": "not checked against the words: hear this project with speech_hear first, so the Short starts and ends on whole sentences",
                    }),
                ),
            };
            let made = ask(
                backend,
                json!({ "method": "project.extract", "path": path, "name": text(arguments, "name")?, "start": from, "end": to }),
            )?;
            let made = made["path"]
                .as_str()
                .ok_or_else(|| ApiError::failed("the new project did not say where it is"))?
                .to_owned();
            if let Ok(mut kept) = CUT.lock() {
                while kept.len() >= REMEMBERED {
                    kept.pop_first();
                }
                kept.insert(made.clone(), cut);
            }
            let wanted = arguments
                .get("shape")
                .and_then(Value::as_str)
                .unwrap_or("9:16");
            shape(&made, Some(wanted), backend)?;
            (follow(&made, Vec::new(), backend)?, made)
        }
    };
    let started = ask(backend, request)?;
    let job = started["job"]
        .as_str()
        .ok_or_else(|| ApiError::failed("it did not start"))?;
    Ok(Some((job.to_owned(), path)))
}

/// A Short's stretch moved to whole sentences, and its first and last words.
#[derive(Debug, PartialEq)]
struct Snapped {
    start: f64,
    end: f64,
    opens: String,
    closes: String,
}

/// Whether `word` ends a sentence.
fn closes(word: &str) -> bool {
    word.trim_end_matches(['"', '\'', '»', '”', ')'])
        .ends_with(['.', '?', '!', '…'])
}

/// `from`..`to` moved so that it starts where a sentence starts and ends
/// where one ends, from the `words` heard: a start in the middle of a
/// sentence goes back to its start, or on to the next when that is more
/// than [`BACK`] away; an end in the middle goes on to the sentence's end,
/// or back to the one before when that is more than [`ON`] away or would
/// make it longer than [`LONGEST`]. None when nothing is said in it, or no
/// sentence is ever ended.
fn sentences(words: &[crate::hear::Word], from: f64, to: f64) -> Option<Snapped> {
    let last = words.len().checked_sub(1)?;
    let ends = |at: usize| at == last || closes(&words[at].2);
    if !(0..last).any(|at| closes(&words[at].2)) {
        return None;
    }
    let begins = |at: usize| at == 0 || ends(at - 1);
    // The first word that is not over by `from`, and the last begun by `to`.
    let first = words.iter().position(|word| word.1 > from + 0.05)?;
    let final_ = words.iter().rposition(|word| word.0 < to - 0.05)?;
    if final_ < first {
        return None;
    }
    let opening = if begins(first) {
        first
    } else {
        let back = (0..first).rev().find(|&at| begins(at)).unwrap_or(0);
        let next = (first + 1..=final_).find(|&at| begins(at));
        match next {
            Some(next) if from - words[back].0 > BACK => next,
            _ => back,
        }
    };
    let start = if opening == first && from <= words[first].0 {
        from
    } else {
        words[opening].0
    };
    let closing = if ends(final_) {
        final_
    } else {
        let on = (final_..=last).find(|&at| ends(at)).unwrap_or(last);
        let back = (opening..final_)
            .rev()
            .find(|&at| ends(at) && words[at].1 - start >= SHORTEST);
        let fits = words[on].1 - to <= ON && words[on].1 - start <= LONGEST;
        match back {
            Some(back) if !fits => back,
            _ => on,
        }
    };
    let end = if closing == final_ && to >= words[final_].1 {
        to
    } else {
        words[closing].1
    };
    let said = |range: std::ops::RangeInclusive<usize>| {
        words[range]
            .iter()
            .map(|word| word.2.as_str())
            .collect::<Vec<_>>()
            .join(" ")
    };
    Some(Snapped {
        start,
        end,
        opens: said(opening..=(opening + SAID - 1).min(closing)),
        closes: said(closing.saturating_sub(SAID - 1).max(opening)..=closing),
    })
}

/// The project's frame made `wanted`, its rate kept.
fn shape(path: &str, wanted: Option<&str>, backend: &mut dyn Backend) -> Result<(), ApiError> {
    let Some(wanted) = wanted else { return Ok(()) };
    let (_, width, height) = SHAPES
        .into_iter()
        .find(|shape| shape.0 == wanted)
        .ok_or_else(|| ApiError::invalid(format!("unknown shape {wanted:?}")))?;
    let settings =
        ask(backend, json!({ "method": "project.get", "path": path }))?["settings"].clone();
    if settings["width"] == width && settings["height"] == height {
        return Ok(());
    }
    ask(
        backend,
        json!({ "method": "project.setVideo", "path": path, "video": {
            "width": width, "height": height, "rateNum": settings["rateNum"], "rateDen": settings["rateDen"],
        } }),
    )?;
    Ok(())
}

/// The request that looks for the person in `ids`, or in the pictures of
/// the lane that has the most of them.
fn follow(path: &str, mut ids: Vec<String>, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    if ids.is_empty() {
        let view = summary::view(&ask(
            backend,
            json!({ "method": "project.get", "path": path }),
        )?);
        let mut lanes: BTreeMap<String, (f64, Vec<String>)> = BTreeMap::new();
        for clip in view["timeline"]["clips"].as_array().into_iter().flatten() {
            if clip["kind"] != "video" && clip["kind"] != "image" {
                continue;
            }
            let (Some(lane), Some(id)) = (clip["track"].as_str(), clip["id"].as_str()) else {
                continue;
            };
            let held = lanes.entry(lane.to_owned()).or_default();
            held.0 += clip["duration"].as_f64().unwrap_or(0.0);
            held.1.push(id.to_owned());
        }
        ids = lanes
            .into_values()
            .max_by(|a, b| a.0.total_cmp(&b.0))
            .map(|lane| lane.1)
            .unwrap_or_default();
    }
    if ids.is_empty() {
        return Err(ApiError::invalid("there is no picture on the timeline"));
    }
    Ok(json!({ "method": "picture.follow", "path": path, "clipIds": ids }))
}

/// Every clip made to fill the frame and slid as it was found, one step.
/// Answers with the clips nobody was seen in.
fn lay(path: &str, event: &Value, backend: &mut dyn Backend) -> Result<Vec<Value>, ApiError> {
    let mut nobody = Vec::new();
    let mut commands = Vec::new();
    for clip in event["follow"].as_array().into_iter().flatten() {
        let id = &clip["clipId"];
        if clip["person"] != true {
            nobody.push(id.clone());
        }
        commands.push(json!({ "op": "clearClipKeys", "clipId": id, "property": "offsetX" }));
        commands.push(json!({ "op": "frameClip", "clipId": id, "framing": "fill" }));
        let keys = clip["keys"].as_array().cloned().unwrap_or_default();
        match keys.as_slice() {
            [] => {}
            [only] => commands.push(json!({ "op": "setClipTransform", "clipId": id, "offsetX": only["value"] })),
            many => commands.extend(many.iter().map(|key| {
                json!({ "op": "setClipKey", "clipId": id, "property": "offsetX", "at": key["at"], "value": key["value"], "ease": SOFT })
            })),
        }
    }
    batch(path, &commands, backend)?;
    Ok(nobody)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn said(text: &str) -> Vec<crate::hear::Word> {
        text.split_whitespace()
            .enumerate()
            .map(|(at, word)| (at as f64, at as f64 + 1.0, word.to_owned()))
            .collect()
    }

    const TALK: &str = "Hola a todos. Hoy les cuento algo. Las hormigas cultivan hongos desde hace millones de años. Nadie se lo enseñó. Y funciona.";

    #[test]
    fn an_end_in_the_middle_of_a_sentence_goes_on_to_its_end() {
        let words = said(TALK);
        // "Las" is word 7 and the sentence ends at "años." (word 15).
        let snap = sentences(&words, 7.0, 11.5).expect("a stretch");
        assert_eq!((snap.start, snap.end), (7.0, 16.0));
        assert!(snap.closes.ends_with("años."), "{snap:?}");
        assert!(snap.opens.starts_with("Las hormigas"), "{snap:?}");
    }

    #[test]
    fn a_start_in_the_middle_of_a_sentence_goes_back_to_its_start() {
        let words = said(TALK);
        let snap = sentences(&words, 9.5, 16.0).expect("a stretch");
        assert_eq!((snap.start, snap.end), (7.0, 16.0));
    }

    #[test]
    fn a_start_far_into_a_long_sentence_goes_on_to_the_next() {
        let long =
            format!("Uno dos tres cuatro cinco seis siete ocho nueve diez once doce. {TALK}");
        let words = said(&long);
        let snap = sentences(&words, 10.0, 30.0).expect("a stretch");
        assert_eq!(snap.start, 12.0);
        assert!(snap.opens.starts_with("Hola"), "{snap:?}");
    }

    #[test]
    fn an_end_too_far_from_the_sentences_end_goes_back_to_the_one_before() {
        let tail: Vec<String> = (0..40).map(|at| format!("palabra{at}")).collect();
        let long = format!("{TALK} Entonces {} fin.", tail.join(" "));
        let words = said(&long);
        let snap = sentences(&words, 0.0, 26.0).expect("a stretch");
        assert_eq!(snap.end, 22.0);
        assert!(snap.closes.ends_with("funciona."), "{snap:?}");
    }

    #[test]
    fn a_stretch_on_whole_sentences_stays_as_it_was() {
        let words = said(TALK);
        let snap = sentences(&words, 7.0, 16.0).expect("a stretch");
        assert_eq!((snap.start, snap.end), (7.0, 16.0));
    }

    #[test]
    fn words_without_stops_cannot_be_cut_on() {
        assert_eq!(
            sentences(&said("hola a todos hoy les cuento algo"), 1.0, 4.0),
            None
        );
        assert_eq!(sentences(&[], 1.0, 4.0), None);
    }
}
