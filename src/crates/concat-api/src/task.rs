// SPDX-License-Identifier: AGPL-3.0-or-later

//! What an edit can do by itself, one job each: the voice set apart from
//! the noise (`voice.clean`), a tall frame that follows the person
//! (`picture.follow`), the moments that would make a cover (`cover.find`);
//! and a stretch of the timeline made a project of its own
//! (`project.extract`).

use std::sync::atomic::AtomicBool;
use std::time::{Duration, Instant};

use concat_export::{ClipKind as Drawn, flatten};
use concat_host::study::{self, Candidate};

use super::*;

/// Moments looked at for a cover.
const CANDIDATES: usize = 36;
/// The shortest project made of a stretch, in seconds.
const SHORTEST: f64 = 0.5;

/// Tells of a job's progress, a few times a second at most.
struct Teller {
    events: EventSink,
    job: String,
    path: String,
    task: &'static str,
    told: Option<Instant>,
}

impl Teller {
    fn tell(&mut self, fetching: bool, fraction: f32) {
        if self.told.is_some_and(|at| at.elapsed() < Duration::from_millis(200)) {
            return;
        }
        self.told = Some(Instant::now());
        (self.events)(Event::TaskProgress {
            job: self.job.clone(),
            path: self.path.clone(),
            task: self.task.to_owned(),
            fetching,
            fraction,
        });
    }
}

/// What a job found.
#[derive(Default)]
struct Found {
    follow: Vec<ClipFollow>,
    covers: Vec<CoverMoment>,
}

/// A file whose voice is to be set apart from its noise.
struct Noisy {
    dir: PathBuf,
    source: PathBuf,
    stream: Option<usize>,
}

/// A clip to look for the person in.
struct Shown {
    clip: String,
    file: String,
    size: (u32, u32),
    still: bool,
    start: f64,
    window: f64,
    /// The picture's width once it fills the frame, in frames; one or less
    /// has nowhere to slide.
    wide: f64,
    /// What the crop leaves of the picture's width: from, and how much.
    crop: (f64, f64),
    flipped: bool,
}

impl Api {
    /// Starts `work` as the job of `task`.
    fn task(
        &mut self,
        path: String,
        task: &'static str,
        work: impl FnOnce(&AtomicBool, &mut Teller) -> Result<Found, Halt> + Send + 'static,
    ) -> Result<Started, ApiError> {
        let started = Started {
            job: self.jobs.mint(),
            path: path.clone(),
            output: String::new(),
        };
        let mut teller = Teller {
            events: Arc::clone(&self.events),
            job: started.job.clone(),
            path: path.clone(),
            task,
            told: None,
        };
        let job = started.job.clone();
        self.stoppable(started, task, move |cancel| match work(cancel, &mut teller) {
            Ok(found) => Event::TaskDone {
                job,
                path,
                task: task.to_owned(),
                follow: found.follow,
                covers: found.covers,
            },
            Err(halt) => Event::TaskFailed {
                job,
                path,
                task: task.to_owned(),
                error: halt_error(halt, "It was cancelled"),
            },
        })
    }

    /// [`Request::VoiceClean`].
    pub(super) fn clean_voices(&mut self, path: &str) -> Result<Started, ApiError> {
        let session = self.session(path)?;
        let folder = session.path().to_owned();
        let document = session.document();
        let mut wanted: Vec<Noisy> = Vec::new();
        for (_, item) in document.items.iter() {
            let (Some(mix), dm::Content::Media(cut)) = (&item.sound.voice, &item.content) else {
                continue;
            };
            let Some(file) = document.media.get(cut.media) else {
                continue;
            };
            if mix.kind != dm::VoiceKind::Speech || matches!(file.kind, dm::MediaKind::Image) {
                continue;
            }
            let dir = concat_export::voice_stems_dir(
                Path::new(&folder),
                &file.path,
                cut.stream,
                &mix.kind,
            );
            let done = dir.join("voice.wav").is_file() && dir.join("rest.wav").is_file();
            if !done && !wanted.iter().any(|noisy| noisy.dir == dir) {
                wanted.push(Noisy {
                    dir,
                    source: PathBuf::from(&file.path),
                    stream: cut.stream.map(|index| index as usize),
                });
            }
        }
        self.task(folder, "voice.clean", move |cancel, teller| {
            use concat_speech::isolate::{self, Stems};
            // One at a time, whoever asks: two would write the same parts.
            static TURN: Mutex<()> = Mutex::new(());
            let _turn = TURN.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
            let workers = isolate::workers_for(concat_host::memory::total());
            let count = wanted.len().max(1) as f32;
            for (index, noisy) in wanted.iter().enumerate() {
                // Done by another while this one waited.
                if noisy.dir.join("voice.wav").is_file() && noisy.dir.join("rest.wav").is_file() {
                    continue;
                }
                std::fs::create_dir_all(&noisy.dir).map_err(|error| {
                    Halt::Failed(format!("could not create {}: {error}", noisy.dir.display()))
                })?;
                let stems = Stems {
                    voice: noisy.dir.join("voice.wav"),
                    rest: noisy.dir.join("rest.wav"),
                };
                isolate::isolate(
                    &noisy.source,
                    noisy.stream,
                    &stems,
                    workers,
                    cancel,
                    &mut |fraction| teller.tell(false, (index as f32 + fraction) / count),
                )?;
            }
            Ok(Found::default())
        })
    }

    /// [`Request::PictureFollow`].
    pub(super) fn follow(&mut self, path: &str, ids: &[String]) -> Result<Started, ApiError> {
        if ids.is_empty() {
            return Err(ApiError::invalid("no clip to follow anybody in"));
        }
        let session = self.session(path)?;
        let folder = session.path().to_owned();
        let frame = session.frame();
        let (fw, fh) = (f64::from(frame.width.get()), f64::from(frame.height.get()));
        let document = session.document();
        let mut shown = Vec::with_capacity(ids.len());
        for id in ids {
            let clip = facts(&document, id)?;
            let size = clip.media.as_ref().and_then(|media| media.size);
            let (Some(media), Some(size), Some(item)) =
                (clip.media.as_ref(), size, document.items.get(clip.id))
            else {
                return Err(ApiError::invalid(format!("clip {id} has no picture")));
            };
            let (left, right, top, bottom) = item
                .picture
                .crop
                .map_or((0.0, 0.0, 0.0, 0.0), |crop| (crop.left, crop.right, crop.top, crop.bottom));
            let kept = (1.0 - left - right).max(0.01);
            let width = f64::from(size.width.get()) * kept;
            let height = f64::from(size.height.get()) * (1.0 - top - bottom).max(0.01);
            shown.push(Shown {
                clip: id.clone(),
                file: media.path.clone(),
                size: (size.width.get(), size.height.get()),
                still: clip.kind == Some(ClipKind::Image),
                start: clip.source_start,
                window: clip.duration * clip.speed,
                wide: (width / height) * (fh / fw),
                crop: (left, kept),
                flipped: item.picture.flip_h,
            });
        }
        let cutouts = Arc::clone(&self.cutouts);
        self.task(folder, "picture.follow", move |cancel, teller| {
            let count = shown.len() as f32;
            let mut follow = Vec::with_capacity(shown.len());
            for (index, clip) in shown.iter().enumerate() {
                let still = ClipFollow {
                    clip_id: clip.clip.clone(),
                    person: false,
                    keys: vec![FollowKey { at: 0.0, value: 0.0 }],
                };
                if clip.wide <= 1.002 {
                    follow.push(still);
                    continue;
                }
                let seen = cutouts.follow(
                    &clip.file,
                    clip.size,
                    clip.still,
                    clip.start,
                    clip.window,
                    cancel,
                    &mut |step| {
                        let (fetching, fraction) = mask_progress(step);
                        let whole = if fetching { fraction } else { (index as f32 + fraction) / count };
                        teller.tell(fetching, whole);
                    },
                )?;
                let keys: Vec<FollowKey> = study::path(&seen, 0.5 / clip.wide * clip.crop.1)
                    .into_iter()
                    .map(|(time, x)| {
                        let mut x = (x - clip.crop.0) / clip.crop.1;
                        if clip.flipped {
                            x = 1.0 - x;
                        }
                        let reach = (clip.wide - 1.0) / 2.0;
                        FollowKey {
                            at: (time / clip.window.max(0.001)).clamp(0.0, 1.0),
                            value: ((0.5 - x) * clip.wide).clamp(-reach, reach),
                        }
                    })
                    .collect();
                follow.push(if keys.is_empty() {
                    still
                } else {
                    ClipFollow {
                        clip_id: clip.clip.clone(),
                        person: true,
                        keys,
                    }
                });
            }
            Ok(Found {
                follow,
                ..Found::default()
            })
        })
    }

    /// [`Request::CoverFind`]: the clips themselves looked at, not the
    /// timeline painted: a title over a good moment does not make it worse.
    pub(super) fn find_covers(&mut self, path: &str, count: u32) -> Result<Started, ApiError> {
        let session = self.session(path)?;
        let folder = session.path().to_owned();
        let document = session.document();
        let end = document.showing_end().display_seconds();
        let clips = session
            .showing()
            .map(|showing| flatten::clips(&document, showing, None))
            .unwrap_or_default();
        let candidates: Vec<Candidate> = (0..CANDIDATES)
            .filter_map(|index| {
                let time = end * (index as f64 + 0.5) / CANDIDATES as f64;
                let clip = clips
                    .iter()
                    .filter(|clip| {
                        !clip.hidden
                            && matches!(clip.kind, Drawn::Video | Drawn::Image)
                            && clip.start <= time
                            && time < clip.start + clip.duration
                            && !clip.path.is_empty()
                    })
                    .max_by_key(|clip| clip.track)?;
                Some(Candidate {
                    file: clip.path.clone(),
                    at: clip.source_start + (time - clip.start) * clip.speed,
                    still: clip.kind == Drawn::Image,
                    time,
                })
            })
            .collect();
        if candidates.is_empty() {
            return Err(ApiError::new(
                ErrorCode::Refused,
                "There is no picture on the timeline to choose from",
            ));
        }
        self.task(folder, "cover.find", move |cancel, teller| {
            let best = study::covers(
                &candidates,
                count.clamp(1, 12) as usize,
                cancel,
                &mut |fraction| teller.tell(false, fraction),
            )?;
            Ok(Found {
                covers: best
                    .into_iter()
                    .map(|moment| CoverMoment {
                        time: moment.time,
                        score: moment.score,
                        person: moment.person,
                    })
                    .collect(),
                ..Found::default()
            })
        })
    }

    /// [`Request::ProjectExtract`].
    pub(super) fn extract(
        &mut self,
        path: &str,
        name: &str,
        start: f64,
        end: f64,
    ) -> Result<String, ApiError> {
        let name = name.trim();
        if name.is_empty() {
            return Err(ApiError::invalid("the new project needs a name"));
        }
        let session = self.session(path)?;
        let document = session.document();
        let frame = session.frame();
        let start = start.max(0.0);
        let end = end.min(document.showing_end().display_seconds());
        if !(end - start >= SHORTEST) {
            return Err(ApiError::invalid(format!(
                "a stretch is at least {SHORTEST} s, within the timeline"
            )));
        }
        let location = Path::new(session.path())
            .parent()
            .ok_or_else(|| ApiError::failed("the project has no folder around it"))?
            .to_path_buf();
        self.writable(&location.to_string_lossy())?;
        let free = |name: &str| !location.join(projects::folder_name(name)).exists();
        let name = std::iter::once(name.to_owned())
            .chain((2..1000).map(|turn| format!("{name} {turn}")))
            .find(|name| free(name))
            .ok_or_else(|| ApiError::failed("there are too many projects of that name"))?;
        let info = projects::create(
            &location.to_string_lossy(),
            &name,
            frame.width.get(),
            frame.height.get(),
            i64::from(frame.rate.num()),
            i64::from(frame.rate.den()),
            [0, 0, 0, 255],
        )
        .map_err(ApiError::failed)?;
        let made = info.path.clone();
        let outcome = serde_json::to_vec(&document_json(&document))
            .map_err(|error| ApiError::failed(error.to_string()))
            .and_then(|bytes| {
                std::fs::write(concat_host::session::document_path(Path::new(&made)), bytes)
                    .map_err(|error| ApiError::failed(format!("could not write the project: {error}")))
            })
            .and_then(|()| self.adopt(info).map(drop))
            .and_then(|()| self.keep_only(&made, start, end))
            // Opened afresh, so its undo does not lead back to the whole.
            .and_then(|()| self.close(&made, true))
            .and_then(|()| self.open(&made).map(drop));
        if outcome.is_err() {
            // Nothing is left of a project that could not be made.
            let _ = self.close(&made, false);
            let _ = projects::forget(&self.dirs.config, &made);
            let _ = std::fs::remove_dir_all(&made);
        }
        outcome.map(|()| made)
    }

    /// Everything but `start..end` off the timeline of `path`, and what is
    /// left brought to its beginning.
    fn keep_only(&mut self, path: &str, start: f64, end: f64) -> Result<(), ApiError> {
        let items = |api: &Api| -> Result<Vec<(String, f64, f64)>, ApiError> {
            let session = api.session(path)?;
            let document = session.document();
            let showing = session.showing();
            let mut items: Vec<(String, f64, f64)> = document
                .items
                .iter()
                .filter(|(_, item)| {
                    document.lanes.get(item.lane).map(|lane| lane.sequence) == showing
                })
                .map(|(id, item)| {
                    let from = item.start.display_seconds();
                    let length = concat_doc::TickDur::from(item.len).display_seconds();
                    (id.to_string(), from, from + length)
                })
                .collect();
            items.sort_by(|a, b| a.1.total_cmp(&b.1));
            Ok(items)
        };
        for time in [end, start] {
            let across: Vec<String> = items(&*self)?
                .into_iter()
                .filter(|(_, from, to)| *from < time - 1e-6 && *to > time + 1e-6)
                .map(|(id, _, _)| id)
                .collect();
            if !across.is_empty() {
                self.apply(path, Command::SplitClips { clip_ids: across, time })?;
            }
        }
        let (kept, gone): (Vec<_>, Vec<_>) = items(&*self)?
            .into_iter()
            .partition(|(_, from, to)| (from + to) / 2.0 > start && (from + to) / 2.0 < end);
        if kept.is_empty() {
            return Err(ApiError::invalid("there is nothing on the timeline in that stretch"));
        }
        if !gone.is_empty() {
            self.apply(
                path,
                Command::RemoveClips {
                    clip_ids: gone.into_iter().map(|(id, _, _)| id).collect(),
                    ripple: false,
                },
            )?;
        }
        // One at a time, the first first: each finds its place empty.
        if start > 0.0 {
            for (id, from, _) in kept {
                self.apply(
                    path,
                    Command::MoveClips {
                        moves: vec![wire::ClipMove {
                            clip_id: id,
                            start: (from - start).max(0.0),
                            track_id: None,
                        }],
                    },
                )?;
            }
        }
        // A cover of the whole may be a moment this one does not have.
        self.apply(path, Command::SetCover { cover: None })?;
        Ok(())
    }
}
