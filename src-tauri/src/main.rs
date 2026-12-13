#![windows_subsystem = "windows"]

mod anime;
mod desktop;
mod previews;
mod providers;
mod proxy;
mod sizing;
mod store;
mod stt;
mod subtitles;
mod updates;
mod vk;
use providers::{canonical, ChannelPage, Provider, Source, Video};
use proxy::Proxy;
use reqwest::Client;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{os::windows::process::CommandExt, path::PathBuf, time::Duration};
use store::{file_action, load, save, Store};
use tauri::{Emitter, Manager};

pub fn binary(name: &str) -> PathBuf {
    std::env::current_exe()
        .unwrap()
        .parent()
        .unwrap()
        .join("bin")
        .join(format!("{name}.exe"))
}
pub fn ffmpeg_bin(store: &Store) -> PathBuf {
    store.ffmpeg_override().unwrap_or_else(|| binary("ffmpeg"))
}
#[tauri::command]
async fn search(
    app: tauri::AppHandle,
    store: tauri::State<'_, Store>,
    client: tauri::State<'_, Client>,
    platform: String,
    query: String,
    count: usize,
    lang: String,
    region: String,
    page: Option<usize>,
) -> Result<Vec<Video>, String> {
    Source {
        app: &app,
        name: &platform,
        client: &client,
        cookies: store.cookie_arg(&platform),
        safe: store.safe_search(),
    }
    .search(&query, count.clamp(10, 40), &lang, &region, page.unwrap_or(1))
    .await
    .map_err(message)
}
fn message(err: anyhow::Error) -> String {
    if let Some(http) = err.downcast_ref::<reqwest::Error>() {
        return match http.status() {
            Some(status) => format!("Источник недоступен ({})", status.as_u16()),
            None => "Проверьте подключение к сети".into(),
        };
    }
    err.to_string()
}
#[tauri::command]
async fn resolve(
    app: tauri::AppHandle,
    store: tauri::State<'_, Store>,
    client: tauri::State<'_, Client>,
    proxy: tauri::State<'_, Proxy>,
    platform: String,
    id: String,
    codec: String,
    lang: String,
) -> Result<Value, String> {
    Source {
        app: &app,
        name: &platform,
        client: &client,
        cookies: store.cookie_arg(&platform),
        safe: store.safe_search(),
    }
    .resolve_stream(&id, &proxy, &codec, &lang)
    .await
    .map_err(message)
}
#[tauri::command]
async fn channel(
    app: tauri::AppHandle,
    store: tauri::State<'_, Store>,
    client: tauri::State<'_, Client>,
    platform: String,
    channel_id: String,
    channel_url: String,
    channel_name: String,
    video_id: String,
    page: usize,
    tab: String,
) -> Result<ChannelPage, String> {
    Source {
        app: &app,
        name: &platform,
        client: &client,
        cookies: store.cookie_arg(&platform),
        safe: store.safe_search(),
    }
    .channel(&channel_id, &channel_url, &channel_name, &video_id, page, &tab)
    .await
    .map_err(message)
}
#[tauri::command]
fn open_url(url: String) -> Result<(), String> {
    let parsed = reqwest::Url::parse(&url).map_err(|_| "Некорректная ссылка".to_owned())?;
    let host = parsed.host_str().unwrap_or_default();
    let allowed = parsed.scheme() == "https"
        && (host == "youtube.com"
            || host.ends_with(".youtube.com")
            || host == "rutube.ru"
            || host.ends_with(".rutube.ru")
            || host == "vkvideo.ru"
            || host == "vk.com"
            || host == "vk.ru"
            || host == "aniliberty.top"
            || host.ends_with(".aniliberty.top")
            || host == "yummyani.me"
            || host.ends_with(".yummyani.me")
            || host == "yani.tv"
            || host.ends_with(".yani.tv"));
    if !allowed {
        return Err("Неподдерживаемый адрес".into());
    }
    std::process::Command::new("explorer.exe")
        .arg(parsed.as_str())
        .creation_flags(0x08000000)
        .spawn()
        .map_err(|e| e.to_string())?;
    Ok(())
}
#[tauri::command]
async fn anime_catalog(
    client: tauri::State<'_, Client>,
    sort: String,
    page: Option<usize>,
    count: Option<usize>,
) -> Result<Vec<Video>, String> {
    anime::catalog(&client, &sort, page.unwrap_or(1), count.unwrap_or(24))
        .await
        .map_err(message)
}
#[tauri::command]
async fn sponsor_segments(
    client: tauri::State<'_, Client>,
    video_id: String,
    categories: Vec<String>,
) -> Result<Value, String> {
    if video_id.len() != 11
        || !video_id
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"_-".contains(&c))
        || categories.is_empty()
    {
        return Ok(json!([]));
    }
    let cats = serde_json::to_string(&categories).unwrap_or_else(|_| "[\"sponsor\"]".into());
    let res = client
        .get("https://sponsor.ajay.app/api/skipSegments")
        .query(&[("videoID", video_id.as_str()), ("categories", cats.as_str())])
        .timeout(Duration::from_secs(7))
        .send()
        .await;
    match res {
        Ok(r) if r.status().is_success() => Ok(r.json::<Value>().await.unwrap_or_else(|_| json!([]))),
        Ok(r) if r.status().as_u16() == 404 => Ok(json!([])),
        _ => Ok(json!([])),
    }
}
#[tauri::command]
fn release(proxy: tauri::State<Proxy>) {
    proxy.reset()
}
#[tauri::command]
fn original(platform: String, id: String) -> Result<(), String> {
    let url = canonical(&platform, &id).map_err(message)?;
    std::process::Command::new("explorer.exe")
        .arg(url)
        .creation_flags(0x08000000)
        .spawn()
        .map_err(|e| e.to_string())?;
    Ok(())
}
#[tauri::command]
async fn versions(store: tauri::State<'_, Store>) -> Result<Value, String> {
    async fn version(path: PathBuf, arg: &str) -> String {
        match tokio::process::Command::new(path)
            .creation_flags(0x08000000)
            .arg(arg)
            .output()
            .await
        {
            Ok(out) => String::from_utf8_lossy(&out.stdout)
                .lines()
                .next()
                .unwrap_or_default()
                .split(" Copyright")
                .next()
                .unwrap_or_default()
                .to_owned(),
            Err(_) => "Не найден".into(),
        }
    }
    let ffmpeg_path = ffmpeg_bin(&store);
    let custom_ffmpeg = store.ffmpeg_override().is_some();
    let (yt, ffmpeg) = tokio::join!(
        version(binary("yt-dlp"), "--version"),
        version(ffmpeg_path.clone(), "-version")
    );
    Ok(json!({
        "yt": yt,
        "ffmpeg": ffmpeg,
        "path": ffmpeg_path,
        "customFfmpeg": custom_ffmpeg,
        "app": env!("CARGO_PKG_VERSION")
    }))
}
#[tauri::command]
async fn update(channel: String) -> Result<String, String> {
    static LOCK: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
    let _guard = LOCK.try_lock().map_err(|_| "Проверка уже запущена")?;
    let repo = if channel == "nightly" {
        "yt-dlp-nightly-builds"
    } else {
        "yt-dlp"
    };
    let result: anyhow::Result<String> = async {
        let client = Client::builder()
            .connect_timeout(Duration::from_secs(20))
            .read_timeout(Duration::from_secs(45))
            .build()?;
        let url = format!("https://github.com/yt-dlp/{repo}/releases/latest/download");
        let sums = client
            .get(format!("{url}/SHA2-256SUMS"))
            .send()
            .await?
            .error_for_status()?
            .text()
            .await?;
        let expected = sums
            .lines()
            .find(|line| line.split_whitespace().last() == Some("yt-dlp.exe"))
            .and_then(|line| line.split_whitespace().next())
            .ok_or_else(|| anyhow::anyhow!("Нет контрольной суммы"))?;
        let path = binary("yt-dlp");
        if let Ok(bytes) = tokio::fs::read(&path).await {
            if format!("{:x}", Sha256::digest(bytes)) == expected {
                return Ok("Уже установлена последняя версия yt-dlp".into());
            }
        }
        let bytes = client
            .get(format!("{url}/yt-dlp.exe"))
            .send()
            .await?
            .error_for_status()?
            .bytes()
            .await?;
        if format!("{:x}", Sha256::digest(&bytes)) != expected {
            anyhow::bail!("Ошибка проверки загрузки")
        }
        let tmp = path.with_extension("download");
        tokio::fs::write(&tmp, bytes).await?;
        tokio::fs::rename(tmp, path).await?;
        Ok("yt-dlp обновлён".into())
    }
    .await;
    result.map_err(message)
}

fn main() {
    tauri::Builder::default()
        .manage(desktop::Incoming::default())
        .plugin(tauri_plugin_single_instance::init(|app, args, _| {
            desktop::restore(app);
            desktop::queue(app, args);
        }))
        .plugin(tauri_plugin_global_shortcut::Builder::new().build())
        .setup(|app| {
            desktop::queue(app.handle(), std::env::args().collect());
            app.manage(Store::open(app.path().app_local_data_dir()?)?);
            app.manage(
                Client::builder()
                    .tcp_keepalive(Duration::from_secs(30))
                    .tcp_nodelay(true)
                    .pool_idle_timeout(Duration::from_secs(60))
                    .pool_max_idle_per_host(10)
                    .connect_timeout(Duration::from_secs(8))
                    .timeout(Duration::from_secs(16))
                    .user_agent("Linky/0.4")
                    .build()?,
            );
            app.manage(tauri::async_runtime::block_on(Proxy::start())?);
            Ok(())
        })
        .on_window_event(|window, event| {
            if window.label() == "main" {
                match event {
                    tauri::WindowEvent::Destroyed => window.app_handle().exit(0),
                    tauri::WindowEvent::Resized(size) => {
                        if let Some(view) = window.get_webview("main") {
                            if view.window().label() == "main" {
                                let _ = view.set_size(*size);
                            }
                        }
                        let _ = window.emit_to(
                            "main",
                            "mini-resize",
                            window.is_minimized().unwrap_or(false),
                        );
                    }
                    _ => (),
                }
            } else if window.label() == "mini" {
                match event {
                    tauri::WindowEvent::CloseRequested { api, .. } => {
                        api.prevent_close();
                        let _ = window.emit_to("main", "mini-control", "dismiss");
                    }
                    tauri::WindowEvent::Resized(size) => {
                        if let Some(view) = window.get_webview("main") {
                            if view.window().label() == "mini" {
                                let _ = view.set_size(*size);
                            }
                        }
                    }
                    _ => (),
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            load,
            save,
            file_action,
            store::cookie_import,
            store::cookie_clear,
            store::cookie_browsers,
            store::pick_ffmpeg,
            desktop::mini_hotkey,
            desktop::mini_window,
            desktop::take_links,
            search,
            vk::vk_open,
            vk::vk_position,
            vk::vk_status,
            vk::vk_toggle,
            vk::vk_close,
            vk::vk_retry,
            vk::vk_login,
            resolve,
            channel,
            anime_catalog,
            subtitles::subtitle_search,
            subtitles::subtitle_download,
            stt::stt_status,
            stt::stt_transcribe_chunk,
            open_url,
            sponsor_segments,
            release,
            original,
            versions,
            previews::thumbnail,
            previews::cache,
            update,
            updates::check_app_update,
            updates::download_app_update,
            updates::pause_app_update,
            updates::install_app_update
        ])
        .run(tauri::generate_context!())
        .expect("Не удалось запустить Linky");
}
