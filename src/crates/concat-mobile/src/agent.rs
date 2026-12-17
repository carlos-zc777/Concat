// SPDX-License-Identifier: AGPL-3.0-or-later

//! Agents in: the tools `concat --mcp` serves, over MCP's HTTP transport on
//! the phone's own loopback, through the very API the app edits with.
//!
//! An agent - Claude Code in Termux, or in the Linux the app may carry -
//! edits the project that is on screen, as it is on screen: there is one
//! [`Api`], so one register of open projects, one undo history and one
//! export slot. That is the "live mode" a desktop window does not have yet.
//! After every call the app is told (`agent.call`), so it reads the edit
//! again and the timeline moves while the agent works.
//!
//! The transport is the smallest the protocol allows: each `POST /mcp` is
//! one JSON-RPC message, answered with one JSON body; a notification is
//! answered 202; `GET` (a stream the server would push on) is 405. Behind
//! it runs `concat_mcp::protocol::serve` unchanged, fed line by line, so a
//! tool means here what it means on a desktop.
//!
//! The door is narrow: it listens on 127.0.0.1 alone, every request
//! presents the token the app chose (`Authorization: Bearer ...`), and a
//! request a browser sends (it carries `Origin`) is refused, so no web page
//! the phone opens can reach it.

use std::io::{BufRead, BufReader, Read, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, Ordering};
use std::collections::VecDeque;
use std::sync::{Arc, Condvar, Mutex, mpsc};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use concat_api::{Api, ApiError, Request, Response};
use concat_mcp::Backend;
use serde_json::{Value, json};

/// The longest body read: a tool call's arguments are small.
const MAX_BODY: usize = 16 * 1024 * 1024;
/// The longest a request's head may be.
const MAX_HEAD: usize = 16 * 1024;
/// How long a caller has to send its request.
const READ_TIMEOUT: Duration = Duration::from_secs(30);
/// The longest one tool may run before its caller is told it timed out.
const LONGEST_CALL: Duration = Duration::from_secs(15 * 60);

/// What the app is told after each call an agent makes: the method, and
/// the project folder it named.
pub(crate) type Told = Arc<dyn Fn(&str, Option<&str>) + Send + Sync>;

/// How many ended hearings wait to be asked about.
const ENDED: usize = 8;

/// The hearings that ended, for an agent to collect: the API says so once,
/// in an event, whoever is listening.
#[derive(Default)]
pub(crate) struct Ended {
    events: Mutex<VecDeque<Value>>,
    came: Condvar,
}

impl Ended {
    /// Keeps `event` when it ends a hearing.
    pub(crate) fn note(&self, event: &concat_api::Event) {
        use concat_api::Event;
        if !matches!(
            event,
            Event::FillersDone { .. }
                | Event::FillersFailed { .. }
                | Event::PausesDone { .. }
                | Event::PausesFailed { .. }
                | Event::SpeechDone { .. }
                | Event::SpeechFailed { .. }
                | Event::CutoutDone { .. }
                | Event::CutoutFailed { .. }
                | Event::MeasureDone { .. }
                | Event::MeasureFailed { .. }
                | Event::TaskDone { .. }
                | Event::TaskFailed { .. }
        ) {
            return;
        }
        let Ok(event) = serde_json::to_value(event) else {
            return;
        };
        if let Ok(mut events) = self.events.lock() {
            while events.len() >= ENDED {
                events.pop_front();
            }
            events.push_back(event);
            self.came.notify_all();
        }
    }

    /// The event that ended `job`, waiting `patience` for it.
    fn wait(&self, job: &str, patience: Duration) -> Option<Value> {
        let until = Instant::now() + patience;
        let mut events = self.events.lock().ok()?;
        loop {
            if let Some(at) = events.iter().position(|event| event["job"] == job) {
                return events.remove(at);
            }
            let left = until.checked_duration_since(Instant::now())?;
            events = self.came.wait_timeout(events, left).ok()?.0;
        }
    }
}

/// The app's API as an MCP backend.
struct Shared {
    api: Arc<Mutex<Api>>,
    told: Told,
    ended: Arc<Ended>,
}

impl Backend for Shared {
    fn call(&mut self, request: Request) -> Result<Value, ApiError> {
        let named = serde_json::to_value(&request).unwrap_or(Value::Null);
        let method = named
            .get("method")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned();
        let path = named.get("path").and_then(Value::as_str).map(str::to_owned);
        let response = {
            let mut api = self
                .api
                .lock()
                .map_err(|_| ApiError::failed("the editor stopped after an error; open Corte again"))?;
            api.dispatch(request)
        };
        (self.told)(&method, path.as_deref());
        match response {
            Response::Result(reply) => serde_json::to_value(&reply)
                .map_err(|error| ApiError::failed(format!("the reply did not encode: {error}"))),
            Response::Error(error) => Err(error),
        }
    }

    fn describe(&self) -> Value {
        json!({ "mode": "phone" })
    }

    fn wait_event(&mut self, job: &str, patience: Duration) -> Result<Option<Value>, ApiError> {
        Ok(self.ended.wait(job, patience))
    }
}

/// The MCP session's input: lines handed over one at a time.
struct Lines {
    queue: mpsc::Receiver<Vec<u8>>,
    line: Vec<u8>,
    at: usize,
}

impl Read for Lines {
    fn read(&mut self, buffer: &mut [u8]) -> std::io::Result<usize> {
        if self.at >= self.line.len() {
            match self.queue.recv() {
                Ok(line) => {
                    self.line = line;
                    self.at = 0;
                }
                Err(_) => return Ok(0),
            }
        }
        let count = buffer.len().min(self.line.len() - self.at);
        buffer[..count].copy_from_slice(&self.line[self.at..self.at + count]);
        self.at += count;
        Ok(count)
    }
}

/// The MCP session's output, cut back into lines.
struct Replies {
    out: mpsc::Sender<String>,
    pending: Vec<u8>,
}

impl Write for Replies {
    fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
        self.pending.extend_from_slice(bytes);
        while let Some(end) = self.pending.iter().position(|&byte| byte == b'\n') {
            let line: Vec<u8> = self.pending.drain(..=end).collect();
            let text = String::from_utf8_lossy(&line).trim().to_owned();
            if !text.is_empty() && self.out.send(text).is_err() {
                return Err(std::io::Error::other("the HTTP side is gone"));
            }
        }
        Ok(bytes.len())
    }

    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

/// One MCP session, which every caller shares, one message at a time.
struct Session {
    input: mpsc::Sender<Vec<u8>>,
    output: mpsc::Receiver<String>,
}

impl Session {
    fn start(
        api: Arc<Mutex<Api>>,
        told: Told,
        ended: Arc<Ended>,
    ) -> Result<Session, String> {
        let (input, queue) = mpsc::channel::<Vec<u8>>();
        let (out, output) = mpsc::channel::<String>();
        std::thread::Builder::new()
            .name("corte agent mcp".to_owned())
            .spawn(move || {
                concat_mcp::protocol::serve(
                    BufReader::new(Lines {
                        queue,
                        line: Vec::new(),
                        at: 0,
                    }),
                    Replies {
                        out,
                        pending: Vec::new(),
                    },
                    Box::new(Shared { api, told, ended }),
                );
            })
            .map_err(|error| format!("could not start the agents' session: {error}"))?;
        Ok(Session { input, output })
    }

    /// Hands `message` to the session; for a request, waits for its answer.
    fn exchange(&self, message: &Value) -> Option<Result<String, String>> {
        // What came for a request before this one - a progress note, an
        // answer its caller gave up on - is nobody's now.
        while self.output.try_recv().is_ok() {}
        let mut line = message.to_string().into_bytes();
        line.push(b'\n');
        if self.input.send(line).is_err() {
            return Some(Err("the agents' session ended".to_owned()));
        }
        let id = message.get("id").filter(|_| message.get("method").is_some())?;
        loop {
            match self.output.recv_timeout(LONGEST_CALL) {
                Ok(reply) => {
                    let answers = serde_json::from_str::<Value>(&reply)
                        .ok()
                        .is_some_and(|reply| reply.get("id") == Some(id));
                    if answers {
                        return Some(Ok(reply));
                    }
                }
                Err(_) => return Some(Err("the tool took too long".to_owned())),
            }
        }
    }
}

/// A running door for agents.
pub(crate) struct AgentServer {
    stop: Arc<AtomicBool>,
    port: u16,
    accepting: Option<JoinHandle<()>>,
}

impl AgentServer {
    /// Listens on 127.0.0.1:`port` (0: any free port) for callers that
    /// present `token`.
    pub(crate) fn start(
        api: Arc<Mutex<Api>>,
        told: Told,
        ended: Arc<Ended>,
        port: u16,
        token: String,
    ) -> Result<AgentServer, String> {
        if token.len() < 20 {
            return Err("the key is too short".to_owned());
        }
        let listener = TcpListener::bind(SocketAddr::from((Ipv4Addr::LOCALHOST, port)))
            .map_err(|error| format!("could not listen on port {port}: {error}"))?;
        let port = listener
            .local_addr()
            .map_err(|error| error.to_string())?
            .port();
        let session = Arc::new(Mutex::new(Session::start(api, told, ended)?));
        let stop = Arc::new(AtomicBool::new(false));
        let token = Arc::new(token);
        let accepting = {
            let stop = Arc::clone(&stop);
            std::thread::Builder::new()
                .name("corte agent door".to_owned())
                .spawn(move || {
                    for stream in listener.incoming() {
                        if stop.load(Ordering::Relaxed) {
                            break;
                        }
                        let Ok(stream) = stream else {
                            std::thread::sleep(Duration::from_millis(50));
                            continue;
                        };
                        let session = Arc::clone(&session);
                        let token = Arc::clone(&token);
                        let _ = std::thread::Builder::new()
                            .name("corte agent call".to_owned())
                            .spawn(move || {
                                if let Err(error) = answer(stream, &session, &token) {
                                    log::info!("agent: a call failed: {error}");
                                }
                            });
                    }
                })
                .map_err(|error| format!("could not start listening: {error}"))?
        };
        log::info!("agent: serving MCP on 127.0.0.1:{port}");
        Ok(AgentServer {
            stop,
            port,
            accepting: Some(accepting),
        })
    }

    pub(crate) fn port(&self) -> u16 {
        self.port
    }
}

impl Drop for AgentServer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        // The accept loop wakes for a caller: this one.
        let _ = TcpStream::connect_timeout(
            &SocketAddr::from((Ipv4Addr::LOCALHOST, self.port)),
            Duration::from_secs(1),
        );
        if let Some(thread) = self.accepting.take() {
            let _ = thread.join();
        }
        log::info!("agent: stopped");
    }
}

/// Reads one HTTP request from `stream` and answers it.
fn answer(stream: TcpStream, session: &Mutex<Session>, token: &str) -> Result<(), String> {
    stream
        .set_read_timeout(Some(READ_TIMEOUT))
        .map_err(|error| error.to_string())?;
    let mut writer = stream.try_clone().map_err(|error| error.to_string())?;
    let mut reader = BufReader::new(stream);
    let mut head = String::new();
    let mut headers: Vec<(String, String)> = Vec::new();
    loop {
        let mut line = String::new();
        let read = reader
            .by_ref()
            .take(MAX_HEAD as u64)
            .read_line(&mut line)
            .map_err(|error| error.to_string())?;
        if read == 0 {
            return Err("the caller hung up".to_owned());
        }
        if head.len() + line.len() > MAX_HEAD {
            return reply(&mut writer, 431, "", "");
        }
        let line = line.trim_end_matches(['\r', '\n']).to_owned();
        if head.is_empty() {
            head = line;
            continue;
        }
        if line.is_empty() {
            break;
        }
        if let Some((name, value)) = line.split_once(':') {
            headers.push((name.trim().to_ascii_lowercase(), value.trim().to_owned()));
        }
    }
    let header = |name: &str| {
        headers
            .iter()
            .find(|(key, _)| key == name)
            .map(|(_, value)| value.as_str())
    };
    let mut parts = head.split_whitespace();
    let (method, target) = (parts.next().unwrap_or(""), parts.next().unwrap_or(""));
    if header("origin").is_some() {
        return reply(&mut writer, 403, "", "");
    }
    let presented = header("authorization")
        .and_then(|value| value.strip_prefix("Bearer ").or_else(|| value.strip_prefix("bearer ")))
        .unwrap_or("");
    if !same(presented.trim(), token) {
        std::thread::sleep(Duration::from_millis(300));
        return reply(&mut writer, 401, "", "");
    }
    if target.split('?').next() != Some("/mcp") {
        return reply(&mut writer, 404, "", "");
    }
    match method {
        "POST" => {}
        "DELETE" => return reply(&mut writer, 200, "", ""),
        _ => return reply(&mut writer, 405, "", ""),
    }
    let length: usize = header("content-length")
        .and_then(|value| value.parse().ok())
        .unwrap_or(0);
    if length == 0 || length > MAX_BODY {
        return reply(&mut writer, 400, "", "");
    }
    let mut body = vec![0u8; length];
    reader
        .read_exact(&mut body)
        .map_err(|error| error.to_string())?;
    let message: Value = match serde_json::from_slice(&body) {
        Ok(message @ Value::Object(_)) => message,
        _ => {
            let refusal = json!({ "jsonrpc": "2.0", "id": null, "error": { "code": -32700, "message": "not one JSON-RPC object" } });
            return reply(&mut writer, 400, "application/json", &refusal.to_string());
        }
    };
    let outcome = {
        let session = session
            .lock()
            .map_err(|_| "the agents' session is poisoned".to_owned())?;
        session.exchange(&message)
    };
    match outcome {
        None => reply(&mut writer, 202, "", ""),
        Some(Ok(answer)) => reply(&mut writer, 200, "application/json", &answer),
        Some(Err(why)) => {
            let failure = json!({ "jsonrpc": "2.0", "id": message.get("id"), "error": { "code": -32603, "message": why } });
            reply(&mut writer, 200, "application/json", &failure.to_string())
        }
    }
}

/// Whether two keys are the same, taking as long either way.
fn same(presented: &str, token: &str) -> bool {
    let (a, b) = (presented.as_bytes(), token.as_bytes());
    let mut differ = a.len() ^ b.len();
    for (index, byte) in b.iter().enumerate() {
        differ |= usize::from(a.get(index).copied().unwrap_or(0) ^ byte);
    }
    differ == 0
}

fn reply(writer: &mut TcpStream, status: u16, kind: &str, body: &str) -> Result<(), String> {
    let reason = match status {
        200 => "OK",
        202 => "Accepted",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        405 => "Method Not Allowed",
        _ => "Request Header Fields Too Large",
    };
    let mut head = format!(
        "HTTP/1.1 {status} {reason}\r\nContent-Length: {}\r\nConnection: close\r\n",
        body.len()
    );
    if !kind.is_empty() {
        head.push_str(&format!("Content-Type: {kind}\r\n"));
    }
    if status == 405 {
        head.push_str("Allow: POST, DELETE\r\n");
    }
    if status == 401 {
        head.push_str("WWW-Authenticate: Bearer\r\n");
    }
    head.push_str("\r\n");
    writer
        .write_all(head.as_bytes())
        .and_then(|()| writer.write_all(body.as_bytes()))
        .and_then(|()| writer.flush())
        .map_err(|error| error.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_compare_whole() {
        assert!(same("abcdefghijklmnopqrstu", "abcdefghijklmnopqrstu"));
        assert!(!same("abcdefghijklmnopqrst", "abcdefghijklmnopqrstu"));
        assert!(!same("", "abcdefghijklmnopqrstu"));
        assert!(!same("abcdefghijklmnopqrstuv", "abcdefghijklmnopqrstu"));
    }
}
