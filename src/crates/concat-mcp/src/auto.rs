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
            fields["clipIds"] = clips("The clips to make fill the frame; those of the main lane when empty.");
        }
        Auto::Covers => {
            fields["count"] = json!({ "type": "integer", "minimum": 1, "maximum": 12, "default": 6, "description": "How many." });
        }
        Auto::Short => {
            fields["name"] = json!({ "type": "string", "description": "The new project's name, in the person's language: what the Short is about." });
            fields["start"] = json!({ "type": "number", "minimum": 0, "description": "Where the stretch starts, in seconds on the timeline." });
            fields["end"] = json!({ "type": "number", "minimum": 0.5, "description": "Where it ends." });
            fields["shape"] = json!({ "type": "string", "enum": shapes, "default": "9:16", "description": "Its frame." });
        }
    }
    json!({ "type": "object", "properties": fields, "required": ["path"] })
}

/// `words`, or nothing.
fn or_null(words: &[&str]) -> Vec<Value> {
    words.iter().map(|word| Value::from(*word)).chain([Value::Null]).collect()
}

fn list(arguments: &Value, key: &str) -> Result<Vec<String>, ApiError> {
    match arguments.get(key) {
        None | Some(Value::Null) => Ok(Vec::new()),
        Some(value) => serde_json::from_value(value.clone())
            .map_err(|_| ApiError::invalid(format!("invalid arguments: `{key}` is a list of clip ids"))),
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
pub(crate) fn auto(what: Auto, arguments: &Value, backend: &mut dyn Backend) -> Result<Value, ApiError> {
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
        let status = ask(backend, json!({ "method": "export.status", "job": job })).unwrap_or_default();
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
            event["error"]["message"].as_str().unwrap_or("it did not work"),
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
            ask(backend, json!({ "method": "project.close", "path": path, "save": true }))?;
            // Opened once more, so the list of projects knows its new shape.
            ask(backend, json!({ "method": "project.open", "path": path }))?;
            ask(backend, json!({ "method": "project.close", "path": path }))?;
            Ok(json!({
                "state": "done",
                "project": path,
                "nobody": nobody,
                "note": "the person finds it in the app's list of projects; open it with project_open to go on with it",
            }))
        }
    }
}

/// The job and the project it is for; none when there is nothing to wait for.
fn start(what: Auto, arguments: &Value, backend: &mut dyn Backend) -> Result<Option<(String, String)>, ApiError> {
    let path = text(arguments, "path")?.to_owned();
    let (request, path) = match what {
        Auto::Voice => {
            let ids = list(arguments, "clipIds")?;
            if ids.is_empty() {
                return Err(ApiError::invalid("invalid arguments: `clipIds` names no clip"));
            }
            let back = arguments.get("remove").and_then(Value::as_bool).unwrap_or(false);
            let keep = arguments.get("keep").and_then(Value::as_f64).unwrap_or(KEEP).clamp(0.0, 1.0);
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
            (json!({ "method": "cover.find", "path": path, "count": count }), path)
        }
        Auto::Reframe => {
            shape(&path, arguments.get("shape").and_then(Value::as_str), backend)?;
            let ids = list(arguments, "clipIds")?;
            (follow(&path, ids, backend)?, path)
        }
        Auto::Short => {
            let number = |key: &str| {
                arguments
                    .get(key)
                    .and_then(Value::as_f64)
                    .ok_or_else(|| ApiError::invalid(format!("invalid arguments: missing field `{key}`")))
            };
            let (from, to) = (number("start")?, number("end")?);
            let made = ask(
                backend,
                json!({ "method": "project.extract", "path": path, "name": text(arguments, "name")?, "start": from, "end": to }),
            )?;
            let made = made["path"]
                .as_str()
                .ok_or_else(|| ApiError::failed("the new project did not say where it is"))?
                .to_owned();
            let wanted = arguments.get("shape").and_then(Value::as_str).unwrap_or("9:16");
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

/// The project's frame made `wanted`, its rate kept.
fn shape(path: &str, wanted: Option<&str>, backend: &mut dyn Backend) -> Result<(), ApiError> {
    let Some(wanted) = wanted else { return Ok(()) };
    let (_, width, height) = SHAPES
        .into_iter()
        .find(|shape| shape.0 == wanted)
        .ok_or_else(|| ApiError::invalid(format!("unknown shape {wanted:?}")))?;
    let settings = ask(backend, json!({ "method": "project.get", "path": path }))?["settings"].clone();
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
        let view = summary::view(&ask(backend, json!({ "method": "project.get", "path": path }))?);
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
