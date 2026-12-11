//! Host tests of the API (the JNI function itself only converts bytes).

use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::thread;
use std::time::{Duration, Instant};

use serde_json::{json, Value};

use crate::api::{self, ApiError};

fn call(method: &str, req: Value) -> Value {
    let out = api::call(method, req.to_string().as_bytes());
    serde_json::from_slice(&out).expect("response is JSON")
}

fn ok(method: &str, req: Value) -> Value {
    let r = call(method, req);
    assert_eq!(r["ok"], true, "{method}: {r}");
    r["data"].clone()
}

#[test]
fn unknown_method_and_bad_json() {
    let r = call("nope", json!({}));
    assert_eq!(r["ok"], false);
    assert_eq!(r["error"], "unknown method \"nope\"");

    let out = api::call("ytdlp", b"{not json");
    let r: Value = serde_json::from_slice(&out).unwrap();
    assert_eq!(r["ok"], false);
    assert!(
        r["error"].as_str().unwrap().starts_with("invalid request"),
        "{r}"
    );
}

#[test]
fn empty_request_means_defaults() {
    let out = api::call("version", b"");
    let r: Value = serde_json::from_slice(&out).unwrap();
    assert_eq!(r["ok"], true);
    assert_eq!(r["data"], api::VERSION);
}

#[test]
fn panics_become_errors() {
    let r = api::guard("boom", || panic!("kaboom"));
    let e: ApiError = r.unwrap_err();
    assert!(format!("{e:?}").contains("internal error: kaboom"));
}

#[test]
fn ytdlp_failure_is_marked_unsupported() {
    let r = call(
        "ytdlp",
        json!({"json": "", "stderr": "ERROR: Unsupported URL: https://example.com/x", "exitCode": 1, "platform": ""}),
    );
    assert_eq!(r["ok"], false);
    assert_eq!(r["unsupported"], true, "{r}");

    let r = call(
        "ytdlp",
        json!({"json": "", "stderr": "ERROR: [youtube] x: Private video", "exitCode": 1, "platform": "YouTube"}),
    );
    assert_eq!(r["ok"], false);
    assert_eq!(r["unsupported"], false, "{r}");
}

#[test]
fn ytdlp_output_becomes_options() {
    let info = json!({
        "id": "x",
        "title": "Clip",
        "webpage_url": "https://example.com/v/1",
        "extractor": "generic", "extractor_key": "Generic",
        "duration": 12.0,
        "formats": [
            {"format_id": "18", "url": "https://example.com/v.mp4", "ext": "mp4", "protocol": "https",
             "vcodec": "avc1.42001E", "acodec": "mp4a.40.2", "height": 360, "width": 640},
            {"format_id": "140", "url": "https://example.com/a.m4a", "ext": "m4a", "protocol": "https",
             "vcodec": "none", "acodec": "mp4a.40.2", "abr": 128.0}
        ]
    });
    let d = ok(
        "ytdlp",
        json!({"json": info.to_string(), "stderr": "", "exitCode": 0, "platform": "Example"}),
    );
    assert_eq!(d["pageUrl"], "https://example.com/v/1");
    assert_eq!(d["title"], "Clip");
    assert_eq!(d["extractor"], "Generic");
    let opts = d["options"].as_array().unwrap();
    assert!(!opts.is_empty(), "{d}");
    assert_eq!(opts[0]["id"], "y0");
    assert_eq!(opts[0]["height"], 360);
}

#[test]
fn instagram_queries_and_errors() {
    let q = ok(
        "instaQuery",
        json!({"url": "https://www.instagram.com/p/DAbCdEfGhIj/"}),
    );
    assert_eq!(q["kind"], "post");
    assert_eq!(q["shortcode"], "DAbCdEfGhIj");

    let r = call(
        "instaQuery",
        json!({"url": "https://www.instagram.com/someone/"}),
    );
    assert_eq!(r["ok"], false);
    assert!(r.get("code").is_some(), "{r}");

    let q = ok(
        "threadsQuery",
        json!({"url": "https://www.threads.net/@someone/post/DAbCdEfGhIj"}),
    );
    assert_eq!(q["kind"], "threads");

    let r = call("instaParse", json!({"body": "{}"}));
    assert_eq!(r["ok"], false);
    assert!(r.get("code").is_some(), "{r}");
}

#[test]
fn music_pick_reads_a_search() {
    let search = json!({"entries": [
        {"id": "a1", "title": "Song", "channel": "Artist - Topic", "duration": 200.0},
        {"id": "b2", "title": "Other thing", "channel": "Someone", "duration": 30.0}
    ]});
    let d = ok(
        "musicPick",
        json!({"searchJson": search.to_string(), "meta": {"title": "Song", "artist": "Artist", "duration": 200.0}}),
    );
    let c = d["candidates"].as_array().unwrap();
    assert!(!c.is_empty(), "{d}");
}

// ---------------------------------------------------------------- jobs

/// A tiny HTTP/1.1 server for one file, with Range support.
fn serve(body: Vec<u8>) -> String {
    let l = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = l.local_addr().unwrap();
    let body = std::sync::Arc::new(body);
    thread::spawn(move || {
        for s in l.incoming().flatten() {
            let body = body.clone();
            thread::spawn(move || answer(s, &body));
        }
    });
    format!("http://{addr}/video.mp4")
}

fn answer(s: TcpStream, body: &[u8]) {
    let mut r = BufReader::new(s.try_clone().unwrap());
    let mut first = String::new();
    if r.read_line(&mut first).is_err() {
        return;
    }
    let mut range = None;
    loop {
        let mut line = String::new();
        if r.read_line(&mut line).unwrap_or(0) == 0 || line == "\r\n" {
            break;
        }
        let lower = line.to_ascii_lowercase();
        if let Some(v) = lower.strip_prefix("range: bytes=") {
            let (a, b) = v.trim().split_once('-').unwrap_or(("0", ""));
            let a: usize = a.parse().unwrap_or(0);
            let b: usize = b
                .parse()
                .map_or(body.len() - 1, |b: usize| b.min(body.len() - 1));
            range = Some((a, b));
        }
    }
    let head = first.starts_with("HEAD");
    let mut w = s;
    let (status, part, extra) = match range {
        Some((a, b)) if a < body.len() => (
            "206 Partial Content",
            &body[a..=b],
            format!("Content-Range: bytes {a}-{b}/{}\r\n", body.len()),
        ),
        _ => ("200 OK", body, String::new()),
    };
    let _ = write!(
        w,
        "HTTP/1.1 {status}\r\nContent-Type: video/mp4\r\nContent-Length: {}\r\nAccept-Ranges: bytes\r\n{extra}Connection: close\r\n\r\n",
        part.len()
    );
    if !head {
        let _ = w.write_all(part);
    }
    let _ = w.flush();
    let mut sink = Vec::new();
    let _ = r.read_to_end(&mut sink);
}

fn wait_state(id: i64, want: &[&str]) -> Value {
    let deadline = Instant::now() + Duration::from_secs(60);
    let mut since = 0;
    loop {
        let ch = ok("await", json!({"since": since, "timeoutMs": 2000}));
        since = ch["version"].as_i64().unwrap();
        if let Some(j) = ch["jobs"]
            .as_array()
            .unwrap()
            .iter()
            .find(|j| j["id"] == id)
        {
            if want.contains(&j["state"].as_str().unwrap()) {
                return j.clone();
            }
        }
        assert!(Instant::now() < deadline, "job {id} never reached {want:?}");
    }
}

#[test]
fn jobs_end_to_end() {
    // Before init the job methods fail instead of panicking.
    let r = call("status", json!({}));
    assert_eq!(r["ok"], false);
    assert!(r["error"].as_str().unwrap().contains("not initialized"));

    let dir = std::env::temp_dir().join(format!("dvcore-android-test-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();

    let restored = ok(
        "init",
        json!({"dir": dir.join("jobs"), "ffmpeg": {"path": ""}, "maxConcurrent": 2, "connections": 4}),
    );
    assert_eq!(restored, json!([]));
    ok("settings", json!({"maxConcurrent": 3, "connections": 2}));

    let body: Vec<u8> = (0..3_000_000u32).map(|i| (i % 251) as u8).collect();
    let url = serve(body.clone());
    let out = dir.join("out.mp4");
    let id = ok(
        "download",
        json!({
            "kind": "mp4", "url": url, "outPath": out, "headers": {"referer": "https://example.com/"},
            "meta": {"title": "Test video", "pageUrl": "https://example.com/"},
            "musicMeta": null
        }),
    )["id"]
        .as_i64()
        .unwrap();

    let done = wait_state(id, &["done", "error"]);
    assert_eq!(done["state"], "done", "{done}");
    assert_eq!(done["title"], "Test video");
    assert_eq!(done["kind"], "mp4");
    assert_eq!(std::fs::read(&out).unwrap(), body);

    let saved = json!({"uri": "content://media/1", "displayName": "Test video.mp4", "location": "Movies/DownVid", "mime": "video/mp4"});
    ok("markSaved", json!({"id": id, "saved": saved}));
    let all = ok("status", json!({}));
    let j = all
        .as_array()
        .unwrap()
        .iter()
        .find(|j| j["id"] == id)
        .unwrap()
        .clone();
    assert_eq!(j["state"], "saved", "{j}");
    assert_eq!(j["saved"], saved);
    assert!(dir.join("jobs/jobs.json").exists());

    // A second init keeps the running manager.
    assert_eq!(
        ok("init", json!({"dir": dir.join("other")}))
            .as_array()
            .unwrap()
            .len(),
        1
    );

    assert_eq!(ok("pause", json!({"id": 999})), false);
    let r = call(
        "replace",
        json!({"id": 999, "url": "https://example.com/x"}),
    );
    assert_eq!(r["error"], "download not found");

    ok("remove", json!({"id": id}));
    let ch = ok("await", json!({"since": 0, "timeoutMs": 10}));
    assert!(ch["jobs"].as_array().unwrap().iter().all(|j| j["id"] != id));
    assert!(api::snapshot().is_empty());
    let _ = std::fs::remove_dir_all(&dir);
}
