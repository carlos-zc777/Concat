// SPDX-License-Identifier: AGPL-3.0-or-later

//! `support_pictures`: where a video wants a picture to go with the words,
//! written down for the person to choose them.
//!
//! An agent cannot see the phone's gallery. It can say what is missing and
//! when; the app shows the list and, for each, lets the person pick a photo
//! or a video that goes there at once. The list is a file of the project's
//! folder, so it is there tomorrow too.

use std::path::Path;

use concat_api::{ApiError, Request};
use serde_json::{Value, json};

use crate::backend::Backend;

/// The file, in the project's folder.
const FILE: &str = "apoyo.json";
/// The most a list holds: past it nobody goes through it.
const MOST: usize = 40;

/// `support_pictures`' arguments.
pub(crate) fn schema() -> Value {
    json!({
        "type": "object",
        "properties": {
            "path": { "type": "string", "description": "The project folder." },
            "pictures": {
                "type": "array",
                "maxItems": MOST,
                "items": {
                    "type": "object",
                    "properties": {
                        "start": { "type": "number", "minimum": 0, "description": "Seconds on the timeline." },
                        "duration": { "type": "number", "minimum": 0.5, "maximum": 30, "description": "Seconds it stays; 2 to 5 is usual." },
                        "what": { "type": "string", "description": "What should be seen, in a few words, in the person's language: \"hormigas cargando hojas\"." },
                    },
                    "required": ["start", "duration", "what"],
                },
                "description": "The pictures wanted, in place of the list there was; an empty list clears it. Left out, the list is only read.",
            },
        },
        "required": ["path"],
    })
}

/// Writes the list, or reads it.
pub(crate) fn pictures(arguments: &Value, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let path = arguments
        .get("path")
        .and_then(Value::as_str)
        .ok_or_else(|| ApiError::invalid("invalid arguments: missing field `path`"))?;
    // Only an open project is written in: the API says which are.
    backend.call(Request::ProjectGet {
        path: path.to_owned(),
    })?;
    let file = Path::new(path).join(FILE);
    let Some(wanted) = arguments.get("pictures").filter(|wanted| !wanted.is_null()) else {
        let list = std::fs::read(&file)
            .ok()
            .and_then(|bytes| serde_json::from_slice::<Value>(&bytes).ok())
            .unwrap_or_else(|| json!([]));
        return Ok(json!({ "pictures": list }));
    };
    let invalid = |why: &str| ApiError::invalid(format!("invalid arguments: {why}"));
    let wanted = wanted.as_array().ok_or_else(|| invalid("`pictures` is a list"))?;
    if wanted.len() > MOST {
        return Err(invalid(&format!("at most {MOST} pictures")));
    }
    let mut list = Vec::with_capacity(wanted.len());
    for one in wanted {
        let start = one["start"].as_f64().filter(|start| *start >= 0.0);
        let duration = one["duration"].as_f64().filter(|length| *length > 0.0);
        let what = one["what"].as_str().map(str::trim).filter(|what| !what.is_empty());
        let (Some(start), Some(duration), Some(what)) = (start, duration, what) else {
            return Err(invalid("each picture is {start, duration, what}"));
        };
        let what: String = what.chars().take(160).collect();
        list.push(json!({ "start": start, "duration": duration.clamp(0.5, 30.0), "what": what }));
    }
    list.sort_by(|a, b| a["start"].as_f64().unwrap_or(0.0).total_cmp(&b["start"].as_f64().unwrap_or(0.0)));
    std::fs::write(&file, Value::Array(list.clone()).to_string())
        .map_err(|error| ApiError::failed(format!("the list could not be kept: {error}")))?;
    Ok(json!({
        "pictures": list.len(),
        "note": "the person finds them in the editor, under Support pictures (Imágenes de apoyo), and picks each from the gallery",
    }))
}
