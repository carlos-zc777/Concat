// SPDX-License-Identifier: AGPL-3.0-or-later

//! `project_review` and `scenes_find`: what can be measured of an edit, for
//! an agent that is to say what it lacks.
//!
//! An agent asked to look a video over would otherwise guess: it reads
//! times and names, and sees one frame at a time. `project_review` measures
//! the rest - how loud each clip is beside its neighbours, the stretches
//! with no picture, the words out of the frame, the stretches where nothing
//! changes, the files never used - and `scenes_find` looks through a clip's
//! footage for where one shot becomes another. Neither changes anything.

use std::collections::{BTreeMap, BTreeSet};
use std::time::{Duration, Instant};

use base64::Engine as _;
use concat_api::{ApiError, Request};
use serde_json::{Value, json};

use crate::backend::Backend;
use crate::summary;

/// How long one call works before it hands back what it has.
const PATIENCE: Duration = Duration::from_secs(40);
/// Slices a second a sound's outline is read at.
const SLICES: f64 = 20.0;
/// Below this a sound is as good as silent, in dB under full scale.
const SILENT: f64 = -50.0;
/// How far under the loudest clip of its lane a clip is quiet, in dB.
const QUIETER: f64 = 6.0;
/// How long a picture may go without a change before it is worth a look.
const STILL: f64 = 8.0;
/// Pictures a second footage is looked through at.
const LOOKS: f64 = 2.0;
/// Pictures in one strip: the editor waits while one is read.
const STRIP: u32 = 16;
/// Pictures in the closer look at one jump: no more than half a second has
/// frames, at 24 a second.
const CLOSE: u32 = 12;
/// Their height in pixels.
const TILE: u32 = 36;
/// How different two pictures must be, 0 to 1, to be two shots.
const DIFFERENT: f64 = 0.11;

/// `project_review`'s arguments.
pub(crate) fn review_schema() -> Value {
    json!({
        "type": "object",
        "properties": {
            "path": { "type": "string", "description": "The project folder." },
        },
        "required": ["path"],
    })
}

/// `scenes_find`'s arguments.
pub(crate) fn scenes_schema() -> Value {
    json!({
        "type": "object",
        "properties": {
            "path": { "type": "string", "description": "The project folder." },
            "clipId": { "type": "string", "description": "The video clip to look through." },
            "from": { "type": ["number", "null"], "default": null, "description": "Seconds on the timeline to start at: `next` of the answer before, when the clip was too long for one call." },
        },
        "required": ["path", "clipId"],
    })
}

fn text<'a>(arguments: &'a Value, key: &str) -> Result<&'a str, ApiError> {
    arguments
        .get(key)
        .and_then(Value::as_str)
        .ok_or_else(|| ApiError::invalid(format!("invalid arguments: missing field `{key}`")))
}

fn round(value: f64, places: i32) -> f64 {
    let scale = 10f64.powi(places);
    (value * scale).round() / scale
}

fn number(value: &Value, key: &str, default: f64) -> f64 {
    value.get(key).and_then(Value::as_f64).unwrap_or(default)
}

/// The same request an agent would make, so a field the API renames is
/// refused here in words and not by the compiler.
fn ask(backend: &mut dyn Backend, request: Value) -> Result<Value, ApiError> {
    let request: Request = serde_json::from_value(request)
        .map_err(|error| ApiError::failed(format!("the request did not read: {error}")))?;
    backend.call(request)
}

fn project(path: &str, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let view = ask(backend, json!({ "method": "project.get", "path": path }))?;
    Ok(summary::view(&view))
}

fn list(value: &Value) -> Vec<Value> {
    value.as_array().cloned().unwrap_or_default()
}

/// A clip's loudness: the level of its louder parts and its highest peak,
/// both in dB under full scale, its volume counted in.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Level {
    level: f64,
    peak: f64,
}

/// The level of a stretch of outline. The louder third of the slices that
/// are not silence speaks for it, so pauses do not make a voice quiet.
fn level(outline: &[f64], gain: f64) -> Option<Level> {
    let decibels = |share: f64| 20.0 * share.max(1e-6).log10();
    let mut heard: Vec<f64> = outline
        .iter()
        .map(|slice| slice * gain)
        .filter(|slice| decibels(*slice) > SILENT)
        .collect();
    if heard.is_empty() {
        return None;
    }
    heard.sort_by(|a, b| b.total_cmp(a));
    let peak = heard[0];
    let loud = heard.len().div_ceil(3);
    let power = heard[..loud].iter().map(|slice| slice * slice).sum::<f64>() / loud as f64;
    Some(Level {
        level: decibels(power.sqrt()),
        peak: decibels(peak),
    })
}

/// The stretches of `0..end` that `spans` leave open, of `least` seconds or
/// more.
fn open(mut spans: Vec<(f64, f64)>, end: f64, least: f64) -> Vec<(f64, f64)> {
    spans.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut out = Vec::new();
    let mut covered = 0.0_f64;
    for (from, to) in spans {
        if from - covered > least {
            out.push((covered, from));
        }
        covered = covered.max(to);
    }
    if end - covered > least {
        out.push((covered, end));
    }
    out
}

/// The sound of a file as one height a slice, 0 to 1.
fn outline(backend: &mut dyn Backend, path: &str, file: &str) -> Result<(Vec<f64>, f64), ApiError> {
    let peaks = ask(
        backend,
        json!({ "method": "media.peaks", "path": path, "file": file, "perSecond": SLICES }),
    )?;
    let low = list(&peaks["min"]);
    let high = list(&peaks["max"]);
    let heights = low
        .iter()
        .zip(&high)
        .map(|(low, high)| {
            let (low, high) = (low.as_f64().unwrap_or(0.0), high.as_f64().unwrap_or(0.0));
            low.abs().max(high.abs())
        })
        .collect();
    Ok((heights, number(&peaks, "perSecond", SLICES).max(1.0)))
}

/// Measures the timeline showing.
pub(crate) fn review(arguments: &Value, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let path = text(arguments, "path")?;
    let view = project(path, backend)?;
    let timeline = &view["timeline"];
    let clips = list(&timeline["clips"]);
    let media = list(&view["media"]);
    let fps = number(&view["project"], "fps", 30.0).max(1.0);
    let frame = (
        number(&view["project"], "width", 1.0),
        number(&view["project"], "height", 1.0),
    );
    let end = number(timeline, "duration", 0.0);
    let off = |flag: &str| -> BTreeSet<String> {
        list(&timeline["tracks"])
            .iter()
            .filter(|lane| lane[flag] == true)
            .filter_map(|lane| lane["id"].as_str().map(str::to_owned))
            .collect()
    };
    let (hidden, silenced) = (off("hidden"), off("muted"));
    let lane = |clip: &Value| clip["track"].as_str().unwrap_or_default().to_owned();
    let span = |clip: &Value| (number(clip, "start", 0.0), number(clip, "end", 0.0));
    let is = |clip: &Value, kinds: &[&str]| clip["kind"].as_str().is_some_and(|kind| kinds.contains(&kind));

    // How loud each clip is.
    let began = Instant::now();
    let mut outlines: BTreeMap<String, Option<(Vec<f64>, f64)>> = BTreeMap::new();
    let mut levels: Vec<(Value, String, Level)> = Vec::new();
    let mut without = Vec::new();
    let mut unmeasured = Vec::new();
    for clip in clips.iter().filter(|clip| is(clip, &["video", "audio"])) {
        let of = media.iter().find(|item| item["id"] == clip["media"]);
        let Some(file) = of
            .filter(|item| item["hasAudio"] == true || item["kind"] == "audio")
            .and_then(|item| item["path"].as_str())
        else {
            continue;
        };
        if clip["muted"] == true || silenced.contains(&lane(clip)) {
            continue;
        }
        if !outlines.contains_key(file) {
            // A long film is read once and kept; the rest waits its turn.
            if began.elapsed() > PATIENCE {
                unmeasured.push(clip["id"].clone());
                continue;
            }
            outlines.insert(file.to_owned(), outline(backend, path, file).ok());
        }
        let Some(Some((heights, rate))) = outlines.get(file) else {
            unmeasured.push(clip["id"].clone());
            continue;
        };
        let (start, stop) = span(clip);
        let from = number(clip, "sourceStart", 0.0).max(0.0);
        let to = from + (stop - start) * number(clip, "speed", 1.0);
        let first = ((from * rate) as usize).min(heights.len());
        let last = ((to * rate).ceil() as usize).clamp(first, heights.len());
        match level(&heights[first..last], number(clip, "volume", 1.0)) {
            Some(found) => levels.push((clip["id"].clone(), lane(clip), found)),
            None => without.push(clip["id"].clone()),
        }
    }
    let loudest = |track: &str| {
        levels
            .iter()
            .filter(|(_, on, _)| on == track)
            .map(|(_, _, found)| found.level)
            .fold(f64::NEG_INFINITY, f64::max)
    };
    let sound: Vec<Value> = levels
        .iter()
        .map(|(id, track, found)| {
            let mut out = json!({
                "clip": id,
                "track": track,
                "level": round(found.level, 1),
                "peak": round(found.peak, 1),
            });
            let under = loudest(track) - found.level;
            if under >= QUIETER {
                out["quieterThanLane"] = json!(round(under, 1));
                // The volume that would bring it level, held to what its
                // own peak has room for.
                let volume = clips
                    .iter()
                    .find(|clip| clip["id"] == *id)
                    .map_or(1.0, |clip| number(clip, "volume", 1.0));
                let lift = under.min((-1.0 - found.peak).max(0.0));
                out["volumeToMatch"] = json!(round(volume * 10f64.powf(lift / 20.0), 2));
            }
            if found.peak > 0.5 {
                out["tooLoud"] = json!(true);
            }
            out
        })
        .collect();

    // Where there is no picture, and where it goes long without a change.
    let shown: Vec<&Value> = clips
        .iter()
        .filter(|clip| !hidden.contains(&lane(clip)))
        .collect();
    let pictures: Vec<(f64, f64)> = shown
        .iter()
        .filter(|clip| is(clip, &["video", "image"]))
        .map(|clip| span(clip))
        .collect();
    let black = if pictures.is_empty() {
        Vec::new()
    } else {
        open(pictures, end, 1.5 / fps)
    };
    let mut titles: BTreeMap<String, usize> = BTreeMap::new();
    for clip in shown.iter().filter(|clip| is(clip, &["text"])) {
        *titles.entry(lane(clip)).or_default() += 1;
    }
    let mut changes: Vec<(f64, f64)> = Vec::new();
    for clip in &shown {
        // Captions change all the time and hide that the picture does not.
        let captions = is(clip, &["text"]) && titles.get(&lane(clip)).copied().unwrap_or(0) >= 8;
        if captions || !is(clip, &["video", "image", "text", "shape", "layer", "transition", "timeline"]) {
            continue;
        }
        let (from, to) = span(clip);
        changes.extend([(from, from), (to, to)]);
    }
    let still = open(changes, end, STILL);

    // Words drawn past the frame's edge.
    let mut outside = Vec::new();
    if let Ok(bounds) = ask(backend, json!({ "method": "clips.bounds", "path": path })) {
        for block in list(&bounds) {
            let Some(clip) = shown.iter().find(|clip| clip["id"] == block["clipId"] && is(clip, &["text"])) else {
                continue;
            };
            if past(clip, &block, frame) {
                outside.push(json!({ "clip": clip["id"], "at": clip["start"], "text": clip["text"] }));
            }
        }
    }

    let used: BTreeSet<&str> = clips.iter().filter_map(|clip| clip["media"].as_str()).collect();
    let unused: Vec<Value> = media
        .iter()
        .filter(|item| item["id"].as_str().is_some_and(|id| !used.contains(id)))
        .map(|item| json!({ "id": item["id"], "name": item["name"], "kind": item["kind"], "duration": item["duration"] }))
        .collect();
    let mut kinds: BTreeMap<String, usize> = BTreeMap::new();
    for clip in &clips {
        *kinds.entry(clip["kind"].as_str().unwrap_or("unknown").to_owned()).or_default() += 1;
    }
    let pairs = |spans: &[(f64, f64)]| -> Vec<Value> {
        spans
            .iter()
            .map(|(from, to)| json!([round(*from, 2), round(*to, 2)]))
            .collect()
    };
    Ok(json!({
        "project": view["project"],
        "duration": timeline["duration"],
        "clips": kinds,
        "sound": sound,
        "clipsWithoutSound": without,
        "clipsNotMeasured": unmeasured,
        "noPicture": pairs(&black),
        "nothingChanges": pairs(&still),
        "textOutsideFrame": outside,
        "unusedMedia": unused,
        "note": "`level` is how loud a clip's louder parts are and `peak` its highest point, in dB under full scale (0 is the most), its volume counted in but not its keyframes or sound effects; compare clips of one lane, not music with a voice. `volumeToMatch` is the `volume` that brings a quiet clip near the loudest of its lane without breaking up. `nothingChanges` are stretches over 8 s with no cut, title, shape or effect starting or ending: a shot inside a clip may change there (`scenes_find` tells), and keyframes are not counted. `unusedMedia` is what this timeline does not use. If `clipsNotMeasured` is not empty, call again: what was read is kept.",
    }))
}

/// Whether a title's block, as `clips.bounds` measured it, is drawn past
/// the frame: what the app's own look before an export asks.
fn past(clip: &Value, block: &Value, frame: (f64, f64)) -> bool {
    const OVER: f64 = 0.01;
    let (wide, tall) = frame;
    let scale = number(clip, "scale", 1.0);
    let (sin, cos) = number(clip, "rotation", 0.0).to_radians().sin_cos();
    let (px, py) = (
        number(block, "offsetX", 0.0) * wide * scale,
        number(block, "offsetY", 0.0) * tall * scale,
    );
    let x = number(clip, "offsetX", 0.0) * wide + px * cos - py * sin;
    let y = number(clip, "offsetY", 0.0) * tall + px * sin + py * cos;
    let (w, h) = (
        number(block, "width", 0.0) * wide * scale,
        number(block, "height", 0.0) * tall * scale,
    );
    let (w, h) = (
        (w * cos).abs() + (h * sin).abs(),
        (w * sin).abs() + (h * cos).abs(),
    );
    x.abs() + w / 2.0 > wide * (0.5 + OVER) || y.abs() + h / 2.0 > tall * (0.5 + OVER)
}

/// One small picture: its colours, 0 to 1, block by block.
type Tile = Vec<f64>;

/// Blocks across and down a tile is averaged to: a hand that moves changes
/// few of them, another shot changes most.
const BLOCKS: usize = 6;

/// Cuts a strip of `count` pictures into tiles.
fn tiles(png: &[u8], count: usize) -> Result<Vec<Tile>, String> {
    let mut decoder = png::Decoder::new(png);
    decoder.set_transformations(png::Transformations::EXPAND | png::Transformations::STRIP_16);
    let mut reader = decoder.read_info().map_err(|error| error.to_string())?;
    let mut pixels = vec![0; reader.output_buffer_size()];
    let info = reader
        .next_frame(&mut pixels)
        .map_err(|error| error.to_string())?;
    let channels = info.color_type.samples();
    let (width, height) = (info.width as usize / count.max(1), info.height as usize);
    if width < BLOCKS || height < BLOCKS || channels < 3 {
        return Err("the strip is too small to look at".to_owned());
    }
    let mut out = Vec::with_capacity(count);
    for tile in 0..count {
        let mut blocks = vec![0.0; BLOCKS * BLOCKS * 3];
        let mut seen = vec![0.0; BLOCKS * BLOCKS];
        for y in 0..height {
            for x in 0..width {
                let block = (y * BLOCKS / height) * BLOCKS + x * BLOCKS / width;
                let at = y * info.line_size + (tile * width + x) * channels;
                for channel in 0..3 {
                    blocks[block * 3 + channel] += f64::from(pixels[at + channel]) / 255.0;
                }
                seen[block] += 1.0;
            }
        }
        for (at, value) in blocks.iter_mut().enumerate() {
            *value /= seen[at / 3];
        }
        out.push(blocks);
    }
    Ok(out)
}

/// How different two tiles are, 0 to 1.
fn apart(a: &[f64], b: &[f64]) -> f64 {
    let sum: f64 = a.iter().zip(b).map(|(a, b)| (a - b).abs()).sum();
    sum / a.len().max(1) as f64
}

/// The steps between neighbours of `tiles` that may be a cut: the change is
/// large, and well over the changes on both its sides.
fn jumps(tiles: &[Tile]) -> Vec<usize> {
    let steps: Vec<f64> = tiles.windows(2).map(|pair| apart(&pair[0], &pair[1])).collect();
    (0..steps.len())
        .filter(|at| steps[*at] >= DIFFERENT)
        .filter(|at| {
            let before = at.checked_sub(1).map_or(0.0, |before| steps[before]);
            let after = steps.get(at + 1).copied().unwrap_or(0.0);
            steps[*at] >= 1.5 * before.min(after)
        })
        .collect()
}

/// Where in a closer look at one jump the cut is: the step that holds most
/// of the change. `None` when it is spread over many, as a camera's pan is.
fn cut_in(tiles: &[Tile]) -> Option<usize> {
    let steps: Vec<f64> = tiles.windows(2).map(|pair| apart(&pair[0], &pair[1])).collect();
    let (at, most) = steps
        .iter()
        .copied()
        .enumerate()
        .max_by(|a, b| a.1.total_cmp(&b.1))?;
    let rest = steps.iter().sum::<f64>() - most;
    let others = rest / (steps.len().max(2) - 1) as f64;
    (most >= DIFFERENT * 0.8 && most >= 4.0 * others).then_some(at)
}

/// Pictures of `file` across `from..to`, and the seconds each is of.
fn look(
    backend: &mut dyn Backend,
    file: &str,
    from: f64,
    to: f64,
    count: u32,
) -> Result<Vec<Tile>, ApiError> {
    let strip = ask(
        backend,
        json!({ "method": "media.filmstrip", "file": file, "from": from, "to": to, "count": count, "height": TILE }),
    )?;
    let png = base64::engine::general_purpose::STANDARD
        .decode(strip["png"].as_str().unwrap_or_default())
        .map_err(|error| ApiError::failed(format!("the strip did not decode: {error}")))?;
    tiles(&png, count as usize).map_err(ApiError::failed)
}

/// Looks through one clip for where a shot becomes another.
pub(crate) fn scenes(arguments: &Value, backend: &mut dyn Backend) -> Result<Value, ApiError> {
    let path = text(arguments, "path")?;
    let id = text(arguments, "clipId")?;
    let view = project(path, backend)?;
    let clip = list(&view["timeline"]["clips"])
        .into_iter()
        .find(|clip| clip["id"] == id)
        .ok_or_else(|| ApiError::invalid(format!("no clip {id} on this timeline: read timeline_read")))?;
    if clip["kind"] != "video" {
        return Err(ApiError::invalid("only a video clip has shots to find"));
    }
    if clip["speedCurve"] == true {
        return Err(ApiError::invalid(
            "this clip's speed changes along it, so its shots cannot be placed on the timeline",
        ));
    }
    let file = list(&view["media"])
        .iter()
        .find(|item| item["id"] == clip["media"])
        .and_then(|item| item["path"].as_str().map(str::to_owned))
        .ok_or_else(|| ApiError::failed("the clip's file is not in the project"))?;
    let fps = number(&view["project"], "fps", 30.0).max(1.0);
    let speed = number(&clip, "speed", 1.0).max(0.01);
    let (start, stop) = (number(&clip, "start", 0.0), number(&clip, "end", 0.0));
    let first = number(&clip, "sourceStart", 0.0).max(0.0);
    let last = first + (stop - start) * speed;
    let on_timeline = |seconds: f64| start + (seconds - first) / speed;
    let mut from = match arguments.get("from").and_then(Value::as_f64) {
        Some(at) => (first + (at - start) * speed).clamp(first, last),
        None => first,
    };
    let began = Instant::now();
    let length = f64::from(STRIP) / LOOKS;
    let mut cuts: Vec<f64> = Vec::new();
    // Under two frames there is nothing between two pictures.
    while last - from > 2.0 / fps {
        if began.elapsed() > PATIENCE {
            break;
        }
        let to = (from + length).min(last);
        let count = (((to - from) * LOOKS).ceil() as u32).clamp(2, STRIP);
        let slice = (to - from) / f64::from(count);
        let seen = look(backend, &file, from, to, count)?;
        for jump in jumps(&seen) {
            // From the middle of one slice to the middle of the next.
            let left = from + slice * (jump as f64 + 0.5);
            let right = (left + slice).min(last);
            let close = look(backend, &file, left, right, CLOSE)?;
            if let Some(step) = cut_in(&close) {
                let fine = (right - left) / f64::from(CLOSE);
                // A tile is the first frame at or past the middle of its
                // slice, so the new shot starts on the frame after that.
                let seen_at = left + fine * (step as f64 + 1.5);
                let at = on_timeline((seen_at * fps - 1e-6).ceil() / fps);
                let at = (at * fps).round() / fps;
                if cuts.last().is_none_or(|before| at - before > 2.0 / fps) {
                    cuts.push(at);
                }
            }
        }
        // The next strip starts on this one's last picture, so a cut
        // between two strips is seen.
        if to >= last {
            from = last;
            break;
        }
        from = to - slice;
    }
    let done = last - from <= 2.0 / fps;
    let mut edges = vec![start];
    edges.extend(cuts.iter().copied().filter(|at| *at > start && *at < stop));
    edges.push(if done { stop } else { on_timeline(from) });
    let mut out = json!({
        "state": if done { "done" } else { "partial" },
        "clip": id,
        "cuts": cuts.iter().map(|at| round(*at, 3)).collect::<Vec<_>>(),
        "longestShot": round(edges.windows(2).map(|pair| pair[1] - pair[0]).fold(0.0, f64::max), 2),
        "note": "`cuts` are the seconds on the timeline where one shot becomes another: give them to clips_split, or look at each shot with preview_frame a little after its cut. They are right to about a frame. A slow dissolve or a fast pan may be missed or taken for a cut.",
    });
    if !done {
        out["next"] = json!(round(on_timeline(from), 3));
        out["note"] = json!("the clip is long: call scenes_find again with `from` set to `next`, and add its cuts to these.");
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pauses_do_not_make_a_voice_quiet() {
        let steady = level(&[0.5; 30], 1.0).expect("sound");
        let mut broken = vec![0.5; 10];
        broken.extend([0.0; 20]);
        assert_eq!(level(&broken, 1.0), Some(steady));
        assert!((steady.level + 6.02).abs() < 0.01);
        assert_eq!(level(&[0.0; 10], 1.0), None);
        assert!((level(&[0.5; 30], 2.0).expect("sound").peak).abs() < 0.01);
    }

    #[test]
    fn open_stretches_are_found_at_both_ends() {
        let found = open(vec![(5.0, 8.0), (1.0, 4.0), (2.0, 3.0)], 10.0, 0.5);
        assert_eq!(found, [(0.0, 1.0), (4.0, 5.0), (8.0, 10.0)]);
    }

    #[test]
    fn a_jump_is_a_cut_and_a_pan_is_not() {
        let tile = |value: f64| vec![value; 12];
        let cut: Vec<Tile> = [0.1, 0.1, 0.1, 0.8, 0.8, 0.8].map(tile).to_vec();
        assert_eq!(jumps(&cut), [2]);
        assert_eq!(cut_in(&cut), Some(2));
        let pan: Vec<Tile> = [0.1, 0.25, 0.4, 0.55, 0.7, 0.85].map(tile).to_vec();
        assert_eq!(cut_in(&pan), None);
    }
}
