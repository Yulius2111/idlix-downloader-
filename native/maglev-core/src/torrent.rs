//! Streaming torrent: librqbit mengunduh, ExoPlayer memutar lewat HTTP lokal (127.0.0.1, pakai kata sandi acak).
use std::collections::HashSet;
use std::net::SocketAddr;
use std::num::NonZeroU32;
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use anyhow::{anyhow, Context, Result};
use jni::objects::{JClass, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;
use librqbit::api::TorrentIdOrHash;
use librqbit::http_api::{HttpApi, HttpApiOptions};
use librqbit::limits::LimitsConfig;
use librqbit::{
    AddTorrent, AddTorrentOptions, AddTorrentResponse, Api, DhtSessionConfig, Session, SessionOptions,
};
use librqbit_dualstack_sockets::TcpListener;
use parking_lot::Mutex;
use serde_json::{json, Value};
use tokio::sync::watch;

#[derive(Clone)]
struct Engine {
    session: Arc<Session>,
    port: u16,
    password: String,
}

static ENGINE: Mutex<Option<Engine>> = Mutex::new(None);
static CURRENT: Mutex<Option<usize>> = Mutex::new(None);
/// Dinaikkan setiap stop/start: permintaan lama yang masih menunggu metadata langsung batal.
static GENERATION: OnceLock<watch::Sender<u64>> = OnceLock::new();

fn generation() -> &'static watch::Sender<u64> {
    GENERATION.get_or_init(|| watch::channel(0).0)
}

fn runtime() -> Result<&'static tokio::runtime::Runtime> {
    static RT: OnceLock<tokio::runtime::Runtime> = OnceLock::new();
    if let Some(rt) = RT.get() {
        return Ok(rt);
    }
    let rt = tokio::runtime::Builder::new_multi_thread().worker_threads(4).enable_all().build()?;
    Ok(RT.get_or_init(|| rt))
}

async fn engine(dir: PathBuf, password: String) -> Result<Engine> {
    if let Some(e) = ENGINE.lock().clone() {
        return Ok(e);
    }
    // sisa unduhan dari proses sebelumnya dibuang supaya memori HP tidak penuh
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).context("folder cache tidak bisa dibuat")?;
    let session = Session::new_with_opts(
        dir,
        SessionOptions {
            // tanpa persistence: folder bawaan tidak ada di Android
            dht: Some(DhtSessionConfig { bootstrap_addrs: None, port: None, persistence: None }),
            disable_local_service_discovery: true,
            // unggah dibatasi supaya kuota tidak cepat habis
            ratelimits: LimitsConfig { upload_bps: NonZeroU32::new(128 * 1024), download_bps: None },
            ..Default::default()
        },
    )
    .await?;
    let address: SocketAddr = ([127, 0, 0, 1], 0).into();
    let listener = TcpListener::bind_tcp(address, Default::default())?;
    let port = listener.bind_addr().port();
    let http = HttpApi::new(
        Api::new(session.clone(), None, None),
        Some(HttpApiOptions {
            read_only: true,
            basic_auth: Some(("yuhuu".to_string(), password.clone())),
            ..Default::default()
        }),
    );
    tokio::spawn(http.make_http_api_and_run(listener, None));
    let e = Engine { session, port, password };
    *ENGINE.lock() = Some(e.clone());
    Ok(e)
}

async fn remove_current(e: &Engine) {
    let old = CURRENT.lock().take();
    if let Some(id) = old {
        let _ = e.session.delete(TorrentIdOrHash::Id(id), true).await;
    }
}

fn is_video(name: &str) -> bool {
    let n = name.to_ascii_lowercase();
    [".mkv", ".mp4", ".webm", ".avi", ".mov", ".m4v", ".ts"].iter().any(|x| n.ends_with(x))
}

async fn open(dir: PathBuf, password: String, magnet: String, wanted: i32) -> Result<Value> {
    let e = engine(dir, password).await?;
    remove_current(&e).await;
    let added = e
        .session
        .add_torrent(
            AddTorrent::from_url(magnet),
            Some(AddTorrentOptions { overwrite: true, ..Default::default() }),
        )
        .await?;
    let (id, handle) = match added {
        AddTorrentResponse::Added(id, h) | AddTorrentResponse::AlreadyManaged(id, h) => (id, h),
        AddTorrentResponse::ListOnly(_) => return Err(anyhow!("torrent tidak bisa ditambahkan")),
    };
    *CURRENT.lock() = Some(id);
    handle.wait_until_initialized().await?;
    let files: Vec<(String, u64)> = handle.with_metadata(|m| {
        m.file_infos.iter().map(|f| (f.relative_filename.to_string_lossy().into_owned(), f.len)).collect()
    })?;
    let index = usize::try_from(wanted)
        .ok()
        .filter(|i| *i < files.len())
        .or_else(|| {
            files
                .iter()
                .enumerate()
                .filter(|(_, f)| is_video(&f.0))
                .max_by_key(|(_, f)| f.1)
                .map(|(i, _)| i)
        })
        .context("tidak ada file video di torrent ini")?;
    // hanya file yang diputar yang diunduh
    e.session.update_only_files(&handle, &HashSet::from([index])).await?;
    Ok(json!({
        "ok": true,
        "url": format!("http://127.0.0.1:{}/torrents/{}/stream/{}", e.port, id, index),
        "password": e.password,
        "name": files[index].0,
        "size": files[index].1,
    }))
}

fn start(dir: String, password: String, magnet: String, file: i32) -> Result<Value> {
    let rt = runtime()?;
    generation().send_modify(|g| *g += 1);
    let mut cancel = generation().subscribe();
    cancel.borrow_and_update();
    rt.block_on(async move {
        tokio::select! {
            r = tokio::time::timeout(
                Duration::from_secs(90),
                open(PathBuf::from(dir), password, magnet, file),
            ) => r.map_err(|_| anyhow!("tidak ada peer yang menjawab, coba torrent lain"))?,
            _ = cancel.changed() => Err(anyhow!("dibatalkan")),
        }
    })
}

fn stats() -> Value {
    let engine = ENGINE.lock().clone();
    let id = *CURRENT.lock();
    let (Some(e), Some(id)) = (engine, id) else { return json!({}) };
    let Some(handle) = e.session.get(TorrentIdOrHash::Id(id)) else { return json!({}) };
    let v = serde_json::to_value(handle.stats()).unwrap_or_default();
    json!({
        "peers": v.pointer("/live/snapshot/peer_stats/live").and_then(Value::as_u64).unwrap_or(0),
        "mbps": v.pointer("/live/download_speed/mbps").and_then(Value::as_f64).unwrap_or(0.0),
        "done": v.pointer("/progress_bytes").and_then(Value::as_u64).unwrap_or(0),
    })
}

fn stop() {
    generation().send_modify(|g| *g += 1);
    let engine = ENGINE.lock().clone();
    if let (Some(e), Ok(rt)) = (engine, runtime()) {
        rt.spawn(async move { remove_current(&e).await });
    }
}

fn reply(env: &mut JNIEnv, value: Value) -> jstring {
    env.new_string(value.to_string()).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

fn text(env: &mut JNIEnv, s: &JString) -> Result<String> {
    Ok(env.get_string(s)?.into())
}

fn failure(message: String) -> Value {
    json!({ "ok": false, "message": message })
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_browser_TorrentEngine_nativeStart(
    mut env: JNIEnv,
    _c: JClass,
    dir: JString,
    password: JString,
    magnet: JString,
    file: jint,
) -> jstring {
    let args = (|| Ok::<_, anyhow::Error>((text(&mut env, &dir)?, text(&mut env, &password)?, text(&mut env, &magnet)?)))();
    let out = match args {
        Ok((d, p, m)) => std::panic::catch_unwind(move || start(d, p, m, file))
            .unwrap_or_else(|_| Err(anyhow!("mesin torrent error")))
            .unwrap_or_else(|e| failure(format!("{e:#}"))),
        Err(e) => failure(e.to_string()),
    };
    reply(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_browser_TorrentEngine_nativeStats(mut env: JNIEnv, _c: JClass) -> jstring {
    let out = std::panic::catch_unwind(stats).unwrap_or_else(|_| json!({}));
    reply(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_maglev_browser_TorrentEngine_nativeStop(mut env: JNIEnv, _c: JClass) -> jstring {
    let _ = std::panic::catch_unwind(stop);
    reply(&mut env, json!({ "ok": true }))
}
