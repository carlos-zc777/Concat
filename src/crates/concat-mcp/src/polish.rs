// SPDX-License-Identifier: AGPL-3.0-or-later

//! `background_remove`, `volume_match` and `color_auto`: what a person does
//! with one tap in the app, for an agent to do with one call.
//!
//! Each runs a job of the API's and lays what it found on the clips as one
//! undoable step. They take a while, so a call that runs out of patience
//! gives the job back, and is asked again with it.

use std::collections::BTreeMap;
use std::sync::Mutex;
use std::time::Duration;

use concat_api::{ApiError, Request};
use concat_doc::model::{Entry, ItemId};
use serde_json::{Value, json};

use crate::backend::Backend;
use crate::summary;

/// How long one call waits before it hands the job back.
const PATIENCE: Duration = Duration::from_secs(40);
/// How many jobs are remembered.
const REMEMBERED: usize = 8;
/// The colour panel's package.
const ADJUST: &str = "concat.adjust";

/// The tools of this file.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Polish {
    /// `background_remove`.
    Background,
    /// `volume_match`.
    Volume,
    /// `color_auto`.
    Colour,
}

/// The jobs under way, and whose they are.
static JOBS: Mutex<BTreeMap<String, Polish>> = Mutex::new(BTreeMap::new());

fn clips(what: &str) -> Value {
    json!({ "type": "array", "items": { "type": "string" }, "default": [], "description": what })
}

/// A tool's arguments.
pub(crate) fn schema(what: Polish) -> Value {
    let mut fields = json!({
        "path": { "type": "string", "description": "The project folder." },
        "job": { "type": ["string", "null"], "default": null, "description": "One already started: waits for it instead of starting another. The rest is then not needed." },
    });
    match what {
        Polish::Background => {
            fields["clipIds"] = clips("The video or image clips.");
            fields["subject"] = json!({ "type": "string", "enum": ["person", "object"], "default": "person", "description": "What stays. `object`, for a thing that is no person, downloads 180 MB and is very slow on video: pictures only." });
            fields["remove"] = json!({ "type": "boolean", "default": true, "description": "False brings the background back." });
        }
        Polish::Volume => {
            fields["voices"] = clips("The clips in which someone speaks.");
            fields["music"] = clips("The clips that only go with them, to sit well under the voices.");
        }
        Polish::Colour => fields["clipIds"] = clips("The video or image clips."),
    }
    json!({ "type": "object", "properties": fields, "required": ["path"] })
}

fn list(arguments: &Value, key: &str) -> Result<Vec<String>, ApiError> {
    match arguments.get(key) {
        None | Some(Value::Null) => Ok(Vec::new()),
        Some(value) => serde_json::from_value(value.clone())
            .map_err(|_| ApiError::invalid(format!("invalid arguments: `{key}` is a list of clip ids"))),
    }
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

/// Starts the tool's job, or waits for one, and lays on the clips what it
/// found.
pub(crate) fn polish(what: Polish, arguments: &Value, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let path = arguments
        .get("path")
        .and_then(Value::as_str)
        .ok_or_else(|| ApiError::invalid("invalid arguments: missing field `path`"))?;
    let job = match arguments.get("job").and_then(Value::as_str) {
        Some(job) => {
            let known = JOBS.lock().ok().and_then(|jobs| jobs.get(job).copied());
            if known != Some(what) {
                return Err(ApiError::invalid(format!("no job {job} was started here")));
            }
            job.to_owned()
        }
        None => match start(what, path, arguments, backend)? {
            Some(job) => job,
            None => return Ok(json!({ "state": "done" })),
        },
    };
    let Some(event) = backend.wait_event(&job, PATIENCE)? else {
        if let Ok(mut jobs) = JOBS.lock() {
            while jobs.len() >= REMEMBERED {
                jobs.pop_first();
            }
            jobs.insert(job.clone(), what);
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
        Polish::Background => Ok(json!({
            "state": "done",
            "note": "look at it with preview_frame in two or three places: a picture without a person stays whole. What lies on the lanes below now shows behind.",
        })),
        Polish::Volume => level(path, &event, backend),
        Polish::Colour => tint(path, &event, backend),
    }
}

fn start(
    what: Polish,
    path: &str,
    arguments: &Value,
    backend: &mut dyn Backend,
) -> Result<Option<String>, ApiError> {
    let request = match what {
        Polish::Background => {
            let ids = list(arguments, "clipIds")?;
            if ids.is_empty() {
                return Err(ApiError::invalid("invalid arguments: `clipIds` names no clip"));
            }
            let remove = arguments.get("remove").and_then(Value::as_bool).unwrap_or(true);
            let subject = arguments.get("subject").and_then(Value::as_str).unwrap_or("person");
            let cutout = if remove {
                json!({ "mode": "auto", "subject": subject })
            } else {
                Value::Null
            };
            let commands: Vec<Value> = ids
                .iter()
                .map(|id| json!({ "op": "setClipCutout", "clipId": id, "cutout": cutout }))
                .collect();
            batch(path, &commands, backend)?;
            if !remove {
                return Ok(None);
            }
            json!({ "method": "cutout.find", "path": path })
        }
        Polish::Volume => {
            let (voices, music) = (list(arguments, "voices")?, list(arguments, "music")?);
            if voices.is_empty() && music.is_empty() {
                return Err(ApiError::invalid("invalid arguments: `voices` and `music` name no clip"));
            }
            json!({ "method": "clips.measure", "path": path, "voices": voices, "music": music })
        }
        Polish::Colour => {
            let ids = list(arguments, "clipIds")?;
            if ids.is_empty() {
                return Err(ApiError::invalid("invalid arguments: `clipIds` names no clip"));
            }
            json!({ "method": "clips.measure", "path": path, "colour": ids })
        }
    };
    let started = ask(backend, request)?;
    started["job"]
        .as_str()
        .map(|job| Some(job.to_owned()))
        .ok_or_else(|| ApiError::failed("it did not start"))
}

/// The volumes found laid on their clips. One whose volume moves by itself
/// is left: its keys say what a person or an agent wanted.
fn level(path: &str, event: &Value, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let view = summary::view(&ask(backend, json!({ "method": "project.get", "path": path }))?);
    let keyed = |id: &Value| {
        view["timeline"]["clips"].as_array().into_iter().flatten().any(|clip| {
            clip["id"] == *id
                && clip["keyframed"].as_array().is_some_and(|keys| keys.iter().any(|key| key == "volume"))
        })
    };
    let levels = event["levels"].as_array().cloned().unwrap_or_default();
    let (moving, set): (Vec<Value>, Vec<Value>) = levels.into_iter().partition(|level| keyed(&level["clipId"]));
    let commands: Vec<Value> = set
        .iter()
        .map(|level| json!({ "op": "updateClip", "clipId": level["clipId"], "patch": { "volume": level["volume"] } }))
        .collect();
    batch(path, &commands, backend)?;
    Ok(json!({
        "state": "done",
        "set": set,
        "leftAsTheyWere": moving.iter().map(|level| level["clipId"].clone()).collect::<Vec<_>>(),
        "withoutSound": event["skipped"],
        "note": "loudness (LUFS) and peak (dB) are the clip's own, before its volume; `leftAsTheyWere` have volume keyframes",
    }))
}

/// The colour found laid on each clip's own panel, its other knobs and
/// effects as they were.
fn tint(path: &str, event: &Value, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let whole = ask(backend, json!({ "method": "project.get", "path": path }))?;
    let document = concat_doc::file::read(whole["project"].to_string().as_bytes())
        .map_err(|error| ApiError::failed(error.to_string()))?
        .document;
    // A clip's chain as `updateClip` takes it; none for one with something
    // in it that would be lost on the way: a knob that moves, or a part
    // this build cannot read.
    let chain_of = |id: &str| -> Option<Vec<Value>> {
        let item = document.items.get(id.parse::<ItemId>().ok()?)?;
        item.effects
            .iter()
            .map(|entry| match entry {
                Entry::Known(effect) if effect.mask.is_none() && !effect.params.values().any(|param| param.is_keyed()) => {
                    let params: BTreeMap<&String, f64> = effect
                        .params
                        .iter()
                        .filter_map(|(name, param)| param.value.map(|value| (name, value)))
                        .collect();
                    Some(json!({ "id": effect.package, "params": params, "enabled": effect.enabled }))
                }
                _ => None,
            })
            .collect()
    };
    let (mut set, mut fine, mut left, mut commands) = (Vec::new(), Vec::new(), Vec::new(), Vec::new());
    for look in event["looks"].as_array().into_iter().flatten() {
        let Some(id) = look["clipId"].as_str() else { continue };
        let params = look["params"].as_object().cloned().unwrap_or_default();
        if params.is_empty() {
            fine.push(id);
            continue;
        }
        let Some(mut chain) = chain_of(id) else {
            left.push(id);
            continue;
        };
        match chain.iter_mut().find(|link| link["id"] == ADJUST) {
            Some(link) => {
                for (key, value) in params {
                    link["params"][key.as_str()] = value;
                }
            }
            None => chain.insert(0, json!({ "id": ADJUST, "params": params, "enabled": true })),
        }
        commands.push(json!({ "op": "updateClip", "clipId": id, "patch": { "videoEffects": chain } }));
        set.push(look.clone());
    }
    batch(path, &commands, backend)?;
    Ok(json!({
        "state": "done",
        "set": set,
        "alreadyFine": fine,
        "leftAsTheyWere": left,
        "notSeen": event["skipped"],
        "note": "compare with preview_frame; undo it where the light or colour was on purpose",
    }))
}
