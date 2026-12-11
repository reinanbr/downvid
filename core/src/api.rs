//! The whole API: `call(method, request JSON) -> response JSON`, the same
//! methods and JSON the Go core answered (`go/dvcore/api.go` up to 0.3.0).
//!
//! Responses are `{"ok":true,"data":...}` or
//! `{"ok":false,"error":"...", ...extra fields}` ("unsupported" for yt-dlp
//! failures, "code" for Instagram and Threads). Blocking methods (network,
//! `await`) are called off the main thread by the app.

use std::panic::{self, AssertUnwindSafe};
use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::OnceLock;
use std::time::Duration;

use engine::instagram::{self, threads, InstaError};
use engine::jobs::{Changes, Manager, ManagerConfig, Meta, Request, Saved};
use engine::media::Ffmpeg;
use engine::net::Headers;
use engine::{music, scan, ytdlp, CancelToken, Limits};
use serde::de::DeserializeOwned;
use serde::Deserialize;
use serde_json::{json, Map, Value};

use crate::log;

/// The version shown in the app's settings: `DV_VERSION` at build time
/// (scripts/build_rust.sh passes the git tag), else the crate's.
pub const VERSION: &str = match option_env!("DV_VERSION") {
    Some(v) => v,
    None => env!("CARGO_PKG_VERSION"),
};

/// A failed call: the message plus extra response fields.
#[derive(Debug)]
pub struct ApiError {
    msg: String,
    extra: Map<String, Value>,
}

impl ApiError {
    fn new(msg: impl Into<String>) -> Self {
        ApiError {
            msg: msg.into(),
            extra: Map::new(),
        }
    }

    fn with(mut self, key: &str, v: impl Into<Value>) -> Self {
        self.extra.insert(key.into(), v.into());
        self
    }
}

impl From<engine::Error> for ApiError {
    fn from(e: engine::Error) -> Self {
        ApiError::new(e.to_string())
    }
}

type ApiResult = Result<Value, ApiError>;

/// The job queue, created by `init` (once per process).
struct Core {
    jobs: Manager,
    /// Connections of new downloads (the `settings` method changes it).
    connections: AtomicUsize,
}

static CORE: OnceLock<Core> = OnceLock::new();

fn core() -> Result<&'static Core, ApiError> {
    CORE.get()
        .ok_or_else(|| ApiError::new("core not initialized (call init first)"))
}

/// Runs one method; never panics (a panic becomes an error response).
pub fn call(method: &str, req: &[u8]) -> Vec<u8> {
    let out = guard(method, || dispatch(method, req));
    if let Err(e) = &out {
        log::warn(&format!("{method}: {}", e.msg));
    }
    response(out)
}

/// Runs `f`, turning a panic into an error.
pub fn guard(method: &str, f: impl FnOnce() -> ApiResult) -> ApiResult {
    panic::catch_unwind(AssertUnwindSafe(f)).unwrap_or_else(|p| {
        let what = p
            .downcast_ref::<&str>()
            .map(|s| s.to_string())
            .or_else(|| p.downcast_ref::<String>().cloned())
            .unwrap_or_else(|| "panic".into());
        log::error(&format!("{method}: panic: {what}"));
        Err(ApiError::new(format!("internal error: {what}")))
    })
}

fn response(r: ApiResult) -> Vec<u8> {
    let v = match r {
        Ok(data) => json!({ "ok": true, "data": data }),
        Err(e) => {
            let mut m = e.extra;
            m.insert("ok".into(), false.into());
            m.insert("error".into(), e.msg.into());
            Value::Object(m)
        }
    };
    serde_json::to_vec(&v).unwrap_or_else(|_| br#"{"ok":false,"error":"encoding failed"}"#.to_vec())
}

fn decode<T: DeserializeOwned + Default>(req: &[u8]) -> Result<T, ApiError> {
    if req.iter().all(u8::is_ascii_whitespace) {
        return Ok(T::default());
    }
    serde_json::from_slice(req).map_err(|e| ApiError::new(format!("invalid request: {e}")))
}

fn data(v: impl serde::Serialize) -> ApiResult {
    serde_json::to_value(v).map_err(|e| ApiError::new(format!("encoding failed: {e}")))
}

fn dispatch(method: &str, req: &[u8]) -> ApiResult {
    match method {
        "version" => Ok(VERSION.into()),
        "init" => init(req),
        "settings" => settings(req),
        "probe" => probe(req),
        "download" => download(req),
        "await" => await_changes(req),
        "status" => data(core()?.jobs.snapshot()),
        "pause" => with_id(req, |m, id| m.pause(id)),
        "resume" => with_id(req, |m, id| m.resume(id)),
        "cancel" => with_id(req, |m, id| m.cancel(id)),
        "remove" => with_id(req, |m, id| {
            m.remove(id);
            true
        }),
        "replace" => replace(req),
        "markSaved" => mark_saved(req),
        "saveFailed" => save_failed(req),
        "ytdlp" => ytdlp_result(req),
        "musicMeta" => music_meta(req),
        "musicLink" => music_link(req),
        "musicPick" => music_pick(req),
        "instaQuery" => insta_query(req, false),
        "threadsQuery" => insta_query(req, true),
        "instaParse" => insta_parse(req),
        "threadsParse" => threads_parse(req),
        _ => Err(ApiError::new(format!("unknown method \"{method}\""))),
    }
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
struct IdReq {
    id: i64,
}

fn with_id(req: &[u8], f: impl FnOnce(&Manager, i64) -> bool) -> ApiResult {
    let r: IdReq = decode(req)?;
    Ok(f(&core()?.jobs, r.id).into())
}

// ---------------------------------------------------------------- jobs

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
struct InitReq {
    dir: PathBuf,
    ffmpeg: Ffmpeg,
    max_concurrent: usize,
    connections: usize,
}

/// The phone limits with the user's settings (0 = the default).
fn limits(max_concurrent: usize, connections: usize) -> Limits {
    let mut l = Limits::phone();
    if max_concurrent > 0 {
        l.max_jobs = max_concurrent;
    }
    if connections > 0 {
        l.connections = engine::config::clamp_connections(connections);
    }
    l
}

/// Loads `jobs.json` from `dir` and resumes interrupted downloads; returns
/// the job list. A second call returns the current list.
/// `{"dir","ffmpeg":{"path","libraryPath"},"maxConcurrent","connections"}`
fn init(req: &[u8]) -> ApiResult {
    let r: InitReq = decode(req)?;
    if let Some(c) = CORE.get() {
        return data(c.jobs.snapshot());
    }
    let limits = limits(r.max_concurrent, r.connections);
    let connections = limits.connections;
    let (jobs, restored) = Manager::new(ManagerConfig {
        state_dir: (!r.dir.as_os_str().is_empty()).then_some(r.dir),
        ffmpeg: r.ffmpeg.available().then_some(r.ffmpeg),
        limits,
    })?;
    if let Err(c) = CORE.set(Core {
        jobs,
        connections: AtomicUsize::new(connections),
    }) {
        // Another thread won the race: keep its manager.
        c.jobs.shutdown();
        return data(core()?.jobs.snapshot());
    }
    log::info(&format!(
        "init: {} jobs, engine {}",
        restored.len(),
        VERSION
    ));
    data(restored)
}

/// Changes `{"maxConcurrent","connections"}` (0 = unchanged).
fn settings(req: &[u8]) -> ApiResult {
    let r: InitReq = decode(req)?;
    let c = core()?;
    if r.max_concurrent > 0 {
        c.jobs.set_max_concurrent(r.max_concurrent);
    }
    if r.connections > 0 {
        c.connections.store(
            engine::config::clamp_connections(r.connections),
            Ordering::Relaxed,
        );
    }
    Ok(Value::Null)
}

/// Queues a job: `jobs::Request` plus "meta" (what the downloads screen
/// shows) and "musicMeta" (the audio file's tags, the request's own "meta"
/// field) -> `{"id"}`.
fn download(req: &[u8]) -> ApiResult {
    let mut v: Value =
        serde_json::from_slice(req).map_err(|e| ApiError::new(format!("invalid request: {e}")))?;
    let obj = v
        .as_object_mut()
        .ok_or_else(|| ApiError::new("invalid request: not an object"))?;
    let meta: Meta = take(obj, "meta")?;
    let tags: Option<music::Meta> = take(obj, "musicMeta")?;
    let mut r: Request =
        serde_json::from_value(v).map_err(|e| ApiError::new(format!("invalid request: {e}")))?;
    r.meta = tags;
    let c = core()?;
    if r.connections == 0 {
        r.connections = c.connections.load(Ordering::Relaxed);
    }
    let kind = r.kind;
    let id = c.jobs.start(r, meta, None)?;
    log::info(&format!("download #{id}: {}", kind.name()));
    Ok(json!({ "id": id }))
}

fn take<T: DeserializeOwned + Default>(
    obj: &mut Map<String, Value>,
    key: &str,
) -> Result<T, ApiError> {
    match obj.remove(key) {
        None | Some(Value::Null) => Ok(T::default()),
        Some(v) => serde_json::from_value(v)
            .map_err(|e| ApiError::new(format!("invalid request: {key}: {e}"))),
    }
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
struct AwaitReq {
    since: i64,
    timeout_ms: i64,
}

/// Blocks until a job changes after version "since" (or "timeoutMs",
/// 30 s when absent or over 5 minutes).
fn await_changes(req: &[u8]) -> ApiResult {
    let r: AwaitReq = decode(req)?;
    let ms = if r.timeout_ms <= 0 || r.timeout_ms > 5 * 60_000 {
        30_000
    } else {
        r.timeout_ms
    };
    let ch: Changes = core()?
        .jobs
        .await_changes(r.since, Duration::from_millis(ms as u64));
    data(ch)
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
struct ReplaceReq {
    id: i64,
    url: String,
    audio_url: Option<String>,
    headers: Headers,
    chunk_size: u64,
}

/// Gives an expired job new sources: `{"id","url","audioUrl","headers","chunkSize"}`.
fn replace(req: &[u8]) -> ApiResult {
    let r: ReplaceReq = decode(req)?;
    if !core()?.jobs.replace(
        r.id,
        &r.url,
        r.audio_url.as_deref(),
        r.headers,
        r.chunk_size,
    ) {
        return Err(ApiError::new("download not found"));
    }
    Ok(true.into())
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
struct SavedReq {
    id: i64,
    saved: Saved,
    message: String,
}

/// Records where the file was published: `{"id","saved":{...}}`.
fn mark_saved(req: &[u8]) -> ApiResult {
    let r: SavedReq = decode(req)?;
    core()?.jobs.mark_saved(r.id, r.saved);
    Ok(true.into())
}

/// Records that publishing a finished file failed: `{"id","message"}`.
fn save_failed(req: &[u8]) -> ApiResult {
    let r: SavedReq = decode(req)?;
    Ok(core()?.jobs.mark_save_failed(r.id, &r.message).into())
}

// ---------------------------------------------------------------- extraction

/// Scans a page / resolves candidate URLs into options (`scan::Request`).
fn probe(req: &[u8]) -> ApiResult {
    let r: scan::Request = decode(req)?;
    log::info(&format!(
        "probe page={} candidates={} skipPage={}",
        r.page_url,
        r.candidates.len(),
        r.skip_page
    ));
    data(scan::extract(&r, &CancelToken::new())?)
}

/// Turns `yt-dlp -J` output into options: `{"json","stderr","exitCode","platform"}`.
/// Failures carry "unsupported" (try the page scan).
fn ytdlp_result(req: &[u8]) -> ApiResult {
    let r: ytdlp::RunOutput = decode(req)?;
    match ytdlp::from_run(&r) {
        Ok(res) => {
            log::info(&format!(
                "ytdlp: {} {:?}: {} video, {} audio options",
                res.extractor,
                res.title,
                res.options.len(),
                res.audio_options.len()
            ));
            data(res)
        }
        Err(e) => {
            let unsupported = matches!(
                e.root(),
                engine::Error::Extract {
                    unsupported: true,
                    ..
                }
            );
            Err(ApiError::new(e.to_string()).with("unsupported", unsupported))
        }
    }
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
struct MusicMetaReq {
    basic: music::Basic,
    #[serde(rename = "override")]
    over: Option<music::Meta>,
}

/// Resolves song metadata: `{"basic","override"}`.
fn music_meta(req: &[u8]) -> ApiResult {
    let r: MusicMetaReq = decode(req)?;
    let m = music::resolve(&r.basic, r.over.as_ref());
    log::info(&format!(
        "musicMeta: {:?} - {:?} source={:?}",
        m.artist, m.title, m.source
    ));
    data(m)
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
struct UrlReq {
    url: String,
}

/// Reads a Spotify/Deezer/Apple Music link: `{"url"}` -> `{"meta","searchUrl"}`.
fn music_link(req: &[u8]) -> ApiResult {
    let r: UrlReq = decode(req)?;
    let m = music::from_link(&r.url)?;
    let search = music::search_url(&m);
    Ok(json!({ "meta": data(m)?, "searchUrl": search }))
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
struct PickReq {
    search_json: String,
    meta: music::Meta,
    max: usize,
}

/// Ranks a flat YouTube Music search: `{"searchJson","meta","max"}`.
fn music_pick(req: &[u8]) -> ApiResult {
    let r: PickReq = decode(req)?;
    let max = if r.max == 0 { 3 } else { r.max };
    let c = music::candidates(r.search_json.as_bytes(), &r.meta, max)?;
    Ok(json!({ "candidates": c }))
}

fn insta_err(e: InstaError) -> ApiError {
    ApiError::new(e.to_string()).with("code", e.code())
}

/// The query the app's WebView runs for a post, story or Threads link.
fn insta_query(req: &[u8], threads_link: bool) -> ApiResult {
    let r: UrlReq = decode(req)?;
    let q = if threads_link {
        threads::new_threads_query(&r.url)
    } else {
        instagram::new_query(&r.url)
    };
    data(q.map_err(insta_err)?)
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
struct ParseReq {
    body: String,
    story_pk: String,
    shortcode: String,
}

/// Reads the GraphQL answer: `{"body","storyPk"}`. Failures carry "code"
/// (unavailable/login) for the login offer.
fn insta_parse(req: &[u8]) -> ApiResult {
    let r: ParseReq = decode(req)?;
    let res = instagram::parse(r.body.as_bytes(), &r.story_pk).map_err(insta_err)?;
    log::info(&format!(
        "instaParse: {:?} by @{}: {} options",
        res.title,
        res.uploader,
        res.options.len()
    ));
    data(res)
}

/// Reads a Threads post page: `{"body","shortcode"}`.
fn threads_parse(req: &[u8]) -> ApiResult {
    let r: ParseReq = decode(req)?;
    let res = threads::parse_threads(r.body.as_bytes(), &r.shortcode).map_err(insta_err)?;
    log::info(&format!(
        "threadsParse: {:?} by @{}: {} options",
        res.title,
        res.uploader,
        res.options.len()
    ));
    data(res)
}

/// The job list (for tests).
#[cfg(test)]
pub(crate) fn snapshot() -> Vec<engine::jobs::Status> {
    CORE.get().map(|c| c.jobs.snapshot()).unwrap_or_default()
}
