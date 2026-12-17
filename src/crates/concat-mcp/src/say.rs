// SPDX-License-Identifier: AGPL-3.0-or-later

//! `voices_list` and `speech_say`: words read aloud on the device, in a
//! voice the person saved or the phone's own, and put on the timeline.
//!
//! A saved voice is somebody's. Only the person saves one, in the app,
//! where they say it is theirs or that they may; an agent reads with the
//! ones there are and cannot make another.

use std::collections::BTreeMap;
use std::sync::Mutex;
use std::time::Duration;

use concat_api::{ApiError, Request};
use serde_json::{Value, json};

use crate::backend::Backend;

/// How long one call waits before it hands the job back.
const PATIENCE: Duration = Duration::from_secs(40);
/// How many readings are remembered.
const REMEMBERED: usize = 8;
/// The model that reads in a saved voice.
const READER: &str = "pocket-tts";
/// The phone's own voice: its model, and its number.
const PHONE: (&str, i32) = ("system-voice", 3000);
/// The fastest a reading is made to fit: past it words are lost.
const FASTEST: f64 = 1.33;
/// The languages a saved voice reads in.
const LANGUAGES: [&str; 5] = ["es", "en", "pt", "it", "de"];

/// Where a reading goes once it is done.
#[derive(Clone, Debug)]
struct Place {
    start: f64,
    /// Seconds it has to fit in, when it has.
    fit: Option<f64>,
    track: Option<String>,
}

static READINGS: Mutex<BTreeMap<String, Place>> = Mutex::new(BTreeMap::new());

/// `voices_list`'s arguments.
pub(crate) fn voices_schema() -> Value {
    json!({ "type": "object", "properties": {} })
}

/// `speech_say`'s arguments.
pub(crate) fn say_schema() -> Value {
    json!({
        "type": "object",
        "properties": {
            "path": { "type": "string", "description": "The project folder." },
            "text": { "type": "string", "description": "What to say, written as it is said: numbers and abbreviations in words, and punctuation where it pauses." },
            "voice": { "type": "string", "default": "phone", "description": "A saved voice, by its name or id from `voices_list`, or \"phone\" for the phone's own." },
            "language": { "type": "string", "enum": LANGUAGES, "default": "es", "description": "The language of the text, for a saved voice." },
            "start": { "type": "number", "minimum": 0, "default": 0, "description": "Seconds on the timeline to put it at." },
            "fit": { "type": ["number", "null"], "minimum": 0.2, "default": null, "description": "Seconds it has to fit in, as when a line takes another's place: a longer reading is sped up, its pitch kept, to a third faster at most. `tooLong` in the answer says how far it still runs over: shorten the text then." },
            "trackId": { "type": ["string", "null"], "default": null, "description": "A lane with room there; a new one when absent." },
            "job": { "type": ["string", "null"], "default": null, "description": "A reading already started: waits for it instead of starting another. Only `path` is then needed." },
        },
        "required": ["path"],
    })
}

fn ask(backend: &mut dyn Backend, request: Value) -> Result<Value, ApiError> {
    let request: Request = serde_json::from_value(request)
        .map_err(|error| ApiError::failed(format!("the request did not read: {error}")))?;
    backend.call(request)
}

fn has_model(backend: &mut dyn Backend, id: &str) -> Result<bool, ApiError> {
    let models = ask(backend, json!({ "method": "models.list" }))?;
    Ok(models["speech"]
        .as_array()
        .into_iter()
        .flatten()
        .any(|model| model["id"] == id && model["downloaded"] == true))
}

/// The voices there are to read with.
pub(crate) fn voices(backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let saved = ask(backend, json!({ "method": "voices.list" }))?;
    let saved: Vec<Value> = saved
        .as_array()
        .into_iter()
        .flatten()
        .map(|voice| json!({ "id": voice["id"], "name": voice["name"] }))
        .collect();
    Ok(json!({
        "saved": saved,
        "savedCanRead": has_model(backend, READER)?,
        "phone": has_model(backend, PHONE.0)?,
        "note": "the person makes a voice, in Corte: Audio, My voices. `savedCanRead` false means its model is still to be downloaded there.",
    }))
}

/// Reads the text, or waits for a reading, and puts it on the timeline.
pub(crate) fn say(arguments: &Value, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let field = |key: &str| arguments.get(key).and_then(Value::as_str);
    let path = field("path").ok_or_else(|| ApiError::invalid("invalid arguments: missing field `path`"))?;
    let (job, place) = match field("job") {
        Some(job) => {
            let place = READINGS
                .lock()
                .ok()
                .and_then(|mut readings| readings.remove(job))
                .ok_or_else(|| ApiError::invalid(format!("no reading {job} was started here")))?;
            (job.to_owned(), place)
        }
        None => {
            let text = field("text")
                .map(str::trim)
                .filter(|text| !text.is_empty())
                .ok_or_else(|| ApiError::invalid("invalid arguments: missing field `text`"))?;
            let place = Place {
                start: arguments.get("start").and_then(Value::as_f64).unwrap_or(0.0).max(0.0),
                fit: arguments.get("fit").and_then(Value::as_f64).filter(|fit| *fit > 0.1),
                track: field("trackId").map(str::to_owned),
            };
            let voice = field("voice").unwrap_or("phone");
            let language = field("language").unwrap_or("es");
            (start(path, text, voice, language, backend)?, place)
        }
    };
    let Some(event) = backend.wait_event(&job, PATIENCE)? else {
        if let Ok(mut readings) = READINGS.lock() {
            while readings.len() >= REMEMBERED {
                readings.pop_first();
            }
            readings.insert(job.clone(), place);
        }
        return Ok(json!({
            "state": "running",
            "job": job,
            "note": "still reading: call speech_say again with this job",
        }));
    };
    if event.get("error").is_some() {
        return Err(ApiError::failed(
            event["error"]["message"].as_str().unwrap_or("it could not be read"),
        ));
    }
    let file = event["file"].as_str().unwrap_or_default();
    let media = ask(backend, json!({ "method": "media.import", "path": path, "file": file }))?["createdId"].clone();
    if !media.is_string() {
        return Err(ApiError::failed("the reading was made but did not import"));
    }
    let mut edit = |command: Value| ask(backend, json!({ "method": "edit.apply", "path": path, "command": command }));
    let track = match place.track {
        Some(track) => json!(track),
        None => edit(json!({ "op": "addTrack", "bottom": true }))?["createdId"].clone(),
    };
    let added = edit(json!({ "op": "addClip", "mediaId": media, "trackId": track, "start": place.start, "ripple": false }))?;
    let read = event["duration"].as_f64().unwrap_or(0.0);
    let speed = place.fit.map_or(1.0, |fit| (read / fit).clamp(1.0, FASTEST));
    if speed > 1.01 {
        edit(json!({ "op": "setClipSpeed", "clipId": added["createdId"], "speed": speed, "ripple": false }))?;
    }
    let lasts = read / speed;
    let over = place.fit.map_or(0.0, |fit| (lasts - fit).max(0.0));
    let round = |value: f64| (value * 100.0).round() / 100.0;
    Ok(json!({
        "state": "done",
        "clip": added["createdId"],
        "track": track,
        "start": place.start,
        "duration": round(lasts),
        "speed": round(speed),
        "tooLong": if over > 0.05 { json!(round(over)) } else { Value::Null },
        "note": "a model reads: have the person listen to names and numbers",
    }))
}

/// Starts reading; the job.
fn start(
    path: &str,
    text: &str,
    voice: &str,
    language: &str,
    backend: &mut dyn Backend,
) -> Result<String, ApiError> {
    let request = if voice.eq_ignore_ascii_case("phone") {
        json!({ "method": "speech.speak", "path": path, "text": text, "model": PHONE.0, "voice": PHONE.1 })
    } else {
        if !LANGUAGES.contains(&language) {
            return Err(ApiError::invalid(format!("a saved voice does not read in {language:?}")));
        }
        let saved = ask(backend, json!({ "method": "voices.list" }))?;
        let known = saved.as_array().cloned().unwrap_or_default();
        let wanted = voice.trim().to_lowercase();
        let id = known
            .iter()
            .find(|one| one["id"] == voice || one["name"].as_str().is_some_and(|name| name.trim().to_lowercase() == wanted))
            .map(|one| one["id"].clone())
            .ok_or_else(|| {
                let names: Vec<&str> = known.iter().filter_map(|one| one["name"].as_str()).collect();
                ApiError::invalid(format!("no saved voice is called {voice:?}; there is {names:?}. The person makes one in Corte: Audio, My voices"))
            })?;
        // Hundreds of megabytes are the person's to ask for.
        if !has_model(backend, READER)? {
            return Err(ApiError::failed(
                "the model that reads in a saved voice is not downloaded: the person does it in Corte, Audio, My voices",
            ));
        }
        json!({ "method": "speech.speak", "path": path, "text": text, "model": READER, "saved": id, "language": language })
    };
    let started = ask(backend, request)?;
    started["job"]
        .as_str()
        .map(str::to_owned)
        .ok_or_else(|| ApiError::failed("the reading did not start"))
}
