use crate::{canonical, ffmpeg_bin, store::Store};
use anyhow::{anyhow, Result};
use base64::{engine::general_purpose::STANDARD, Engine};
use reqwest::{Client, Url};
use serde_json::Value;
use std::{path::Path, process::Stdio, time::Duration};
use tauri::Manager;
use tokio::{fs, io::AsyncWriteExt, process::Command, sync::Semaphore};
static WORKERS: Semaphore = Semaphore::const_new(4);

async fn frame(client: &Client, id: &str, ffmpeg: &Path) -> Result<Vec<u8>> {
    let info: Value = client
        .get(format!(
            "https://rutube.ru/api/play/options/{id}/?format=json"
        ))
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    if info["is_adult"] == true {
        anyhow::bail!("Недоступно")
    }
    let master = info["video_balancer"]["m3u8"]
        .as_str()
        .ok_or_else(|| anyhow!("Нет потока"))?;
    let playlist = client
        .get(master)
        .send()
        .await?
        .error_for_status()?
        .text()
        .await?;
    let mut variants = playlist
        .lines()
        .filter(|l| l.starts_with("https://") && l.contains(".rutube.ru/"));
    let stream = variants
        .clone()
        .nth(2)
        .or_else(|| variants.next())
        .ok_or_else(|| anyhow!("Нет источника"))?;
    let media = client
        .get(stream)
        .send()
        .await?
        .error_for_status()?
        .text()
        .await?;
    let segments = media
        .lines()
        .filter(|l| !l.is_empty() && !l.starts_with('#'))
        .collect::<Vec<_>>();
    let segment = segments
        .get(segments.len() / 3)
        .ok_or_else(|| anyhow!("Нет кадров"))?;
    let url = Url::parse(stream)?.join(segment)?;
    let bytes = client
        .get(url)
        .send()
        .await?
        .error_for_status()?
        .bytes()
        .await?;
    let mut child = Command::new(ffmpeg)
        .creation_flags(0x08000000)
        .kill_on_drop(true)
        .args([
            "-loglevel",
            "error",
            "-threads",
            "1",
            "-protocol_whitelist",
            "pipe",
            "-f",
            "mpegts",
            "-i",
            "pipe:0",
            "-frames:v",
            "1",
            "-vf",
            "scale=480:-2",
            "-c:v",
            "mjpeg",
            "-q:v",
            "4",
            "-f",
            "image2pipe",
            "pipe:1",
        ])
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()?;
    let mut input = child.stdin.take().unwrap();
    tokio::spawn(async move {
        let _ = input.write_all(&bytes).await;
    });
    let image = child.wait_with_output().await?.stdout;
    if image.is_empty() {
        anyhow::bail!("Нет кадра")
    }
    Ok(image)
}

async fn prune(dir: &Path, limit: u64) -> Result<u64> {
    fs::create_dir_all(dir).await?;
    let mut files = fs::read_dir(dir).await?;
    let mut size = 0;
    let mut paths = Vec::new();
    while let Some(file) = files.next_entry().await? {
        if file.path().extension().is_some_and(|ext| ext == "jpg") {
            let m = file.metadata().await?;
            paths.push((m.modified()?, file.path(), m.len()));
            size += m.len();
        }
    }
    paths.sort_unstable();
    for (_, path, n) in paths {
        if size <= limit {
            break;
        }
        if fs::remove_file(path).await.is_ok() {
            size -= n
        }
    }
    Ok(size)
}
#[tauri::command]
pub async fn cache(app: tauri::AppHandle, limit: u64) -> Result<u64, String> {
    let dir = app
        .path()
        .app_cache_dir()
        .map_err(|e| e.to_string())?
        .join("previews");
    prune(&dir, limit).await.map_err(|e| e.to_string())
}
#[tauri::command]
pub async fn thumbnail(app: tauri::AppHandle, id: String, limit: u64) -> Option<String> {
    let client = app.state::<Client>();
    canonical("Rutube", &id).ok()?;
    let dir = app.path().app_cache_dir().ok()?.join("previews");
    let path = dir.join(format!("{id}.jpg"));

    let image = match fs::read(&path).await {
        Ok(data) if !data.is_empty() => data,
        _ => {
            let _guard = WORKERS.acquire().await.ok()?;
            let ffmpeg = ffmpeg_bin(&app.state::<Store>());
            let image = tokio::time::timeout(Duration::from_secs(12), frame(&client, &id, &ffmpeg))
                .await
                .ok()?
                .ok()?;
            let _ = fs::create_dir_all(&dir).await;
            let tmp = dir.join(uuid::Uuid::new_v4().to_string());
            if fs::write(&tmp, &image).await.is_ok() {
                let _ = fs::rename(tmp, path).await;
            }
            // Prune outside the critical path and avoid enumerating files on every miss.
            static WRITES: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
            if WRITES.fetch_add(1, std::sync::atomic::Ordering::Relaxed) % 32 == 0 {
                tokio::spawn(async move {
                    let _ = prune(&dir, limit).await;
                });
            }
            image
        }
    };
    Some(format!("data:image/jpeg;base64,{}", STANDARD.encode(image)))
}
