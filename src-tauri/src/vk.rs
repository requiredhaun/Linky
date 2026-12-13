use crate::{
    providers::{canonical, ChannelPage, Video},
    proxy::Proxy,
};
use anyhow::{bail, Result};
use std::time::Duration;
use tauri::{WebviewUrl, WebviewWindowBuilder};
use tokio::time::{sleep, timeout};
use uuid::Uuid;

// The public search page renders after navigation. Read only the visible card
// fields in an isolated webview with no access to the main window's commands.
pub async fn search(
    app: &tauri::AppHandle,
    query: &str,
    count: usize,
    interactive: bool,
    page: usize,
) -> Result<Vec<Video>> {
    let page = page.max(1);
    let mut url = reqwest::Url::parse("https://vkvideo.ru/")?;
    url.query_pairs_mut().append_pair("q", query);
    let window = WebviewWindowBuilder::new(
        app,
        format!("vk-{}", Uuid::new_v4().simple()),
        WebviewUrl::External(url),
    )
    .inner_size(1100., 760.)
    .title("VK Видео — поиск")
    .center()
    .visible(false)
    .focused(false)
    .skip_taskbar(!interactive)
    .on_navigation(|url| {
        url.scheme() == "https"
            && matches!(
                url.host_str(),
                Some("vkvideo.ru" | "login.vk.ru" | "login.vk.com" | "id.vk.com" | "id.vk.ru")
            )
    })
    .on_new_window(|_, _| tauri::webview::NewWindowResponse::Deny)
    .on_download(|_, _| false)
    .build()?;
    let scrolls = page.saturating_sub(1).min(6);
    let offset = (page - 1) * count;
    let target_total = page * count;
    let result = timeout(
        Duration::from_secs(if interactive { 120 } else { 20 + (scrolls as u64 * 2) }),
        async {
            let mut verifying = false;
            let mut did_scroll = 0usize;
            loop {
                sleep(Duration::from_millis(380)).await;
                if app.get_webview_window(window.label()).is_none() {
                    bail!("Окно VK закрыто")
                }
                if window.url()?.path().contains("challenge") {
                    if !interactive {
                        bail!("VK запрашивает проверку в окне сервиса.")
                    }
                    if !verifying {
                        window.show()?;
                        window.set_focus()?;
                        verifying = true;
                    }
                    continue;
                }
                let (send, mut recv) = tokio::sync::mpsc::channel(1);
                window.eval_with_callback(include_str!("vk_cards.js"), move |json| {
                    let _ = send.try_send(json);
                })?;
                if let Some(raw) = recv.recv().await {
                    let Ok(mut cards) = serde_json::from_str::<Vec<Video>>(&raw) else {
                        continue;
                    };
                    cards.retain_mut(|v| {
                        let Ok(url) = canonical("VK Видео", &v.id) else {
                            return false;
                        };
                        v.platform = "VK Видео".into();
                        v.url = url;
                        if !v.thumbnail.starts_with("https://") {
                            v.thumbnail.clear()
                        }
                        !v.title.is_empty() && v.title.len() <= 1024
                    });
                    if !cards.is_empty() {
                        if did_scroll < scrolls && cards.len() < target_total {
                            let _ = window.eval("window.scrollTo(0, document.body.scrollHeight)");
                            did_scroll += 1;
                            sleep(Duration::from_millis(700)).await;
                            continue;
                        }
                        let slice: Vec<Video> = cards.into_iter().skip(offset).take(count).collect();
                        return Ok(slice);
                    }
                }
            }
        },
    )
    .await;
    let _ = window.destroy();
    match result {
        Ok(videos) => videos,
        Err(_) => bail!("VK Видео не вернуло карточки. Попробуйте прямую ссылку."),
    }
}

#[tauri::command]
pub async fn vk_retry(
    app: tauri::AppHandle,
    query: String,
    count: usize,
    page: Option<usize>,
) -> Result<Vec<Video>, String> {
    search(&app, &query, count.min(40), true, page.unwrap_or(1))
        .await
        .map_err(|e| e.to_string())
}

#[derive(serde::Deserialize)]
struct VkChannelRaw {
    #[serde(default)]
    name: String,
    #[serde(default)]
    avatar: String,
    #[serde(default)]
    url: String,
    #[serde(default)]
    videos: Vec<Video>,
}

pub async fn channel(
    app: &tauri::AppHandle,
    channel_id: &str,
    channel_url: &str,
    channel_name: &str,
    page: usize,
) -> Result<ChannelPage> {
    let target_url = if channel_url.starts_with("https://vkvideo.ru/") {
        let base = channel_url.trim_end_matches('/');
        if base.ends_with("/all") {
            base.to_owned()
        } else {
            format!("{base}/all")
        }
    } else if let Some(abs) = channel_id.strip_prefix('-') {
        format!("https://vkvideo.ru/@club{abs}/all")
    } else if !channel_id.is_empty() && channel_id.bytes().all(|b| b.is_ascii_digit()) {
        format!("https://vkvideo.ru/@id{channel_id}/all")
    } else if channel_id.starts_with('@') {
        format!("https://vkvideo.ru/{channel_id}/all")
    } else {
        bail!("Не удалось определить адрес канала VK Видео")
    };

    let parsed = reqwest::Url::parse(&target_url)?;
    let window = WebviewWindowBuilder::new(
        app,
        format!("vk-ch-{}", Uuid::new_v4().simple()),
        WebviewUrl::External(parsed),
    )
    .inner_size(1160., 800.)
    .title("VK Видео — канал")
    .center()
    .visible(false)
    .focused(false)
    .skip_taskbar(true)
    .on_navigation(|url| {
        url.scheme() == "https"
            && matches!(
                url.host_str(),
                Some("vkvideo.ru" | "login.vk.ru" | "login.vk.com" | "id.vk.com" | "id.vk.ru")
            )
    })
    .on_new_window(|_, _| tauri::webview::NewWindowResponse::Deny)
    .on_download(|_, _| false)
    .build()?;

    let scrolls = page.saturating_sub(1).min(5);
    let result = timeout(Duration::from_secs(20), async {
        let mut did_scroll = 0usize;
        let mut stable = 0usize;
        let mut last_len = 0usize;
        loop {
            sleep(Duration::from_millis(450)).await;
            if app.get_webview_window(window.label()).is_none() {
                bail!("Окно VK закрыто")
            }
            if window.url()?.path().contains("challenge") {
                bail!("VK запрашивает проверку. Откройте видео на сайте или войдите в окне VK в настройках.")
            }
            let (send, mut recv) = tokio::sync::mpsc::channel(1);
            window.eval_with_callback(include_str!("vk_channel.js"), move |json| {
                let _ = send.try_send(json);
            })?;
            if let Some(raw) = recv.recv().await {
                let Ok(mut data) = serde_json::from_str::<VkChannelRaw>(&raw) else {
                    continue;
                };
                data.videos.retain_mut(|v| {
                    let Ok(url) = canonical("VK Видео", &v.id) else {
                        return false;
                    };
                    v.platform = "VK Видео".into();
                    v.url = url;
                    if !v.thumbnail.starts_with("https://") {
                        v.thumbnail.clear();
                    }
                    if v.channel.is_empty() {
                        v.channel = if !data.name.is_empty() {
                            data.name.clone()
                        } else {
                            channel_name.to_owned()
                        };
                    }
                    if v.channel_id.is_empty() {
                        v.channel_id = channel_id.to_owned();
                    }
                    if v.channel_url.is_empty() {
                        v.channel_url = target_url.clone();
                    }
                    !v.title.is_empty() && v.title.len() <= 1024
                });

                if !data.videos.is_empty() {
                    if did_scroll < scrolls {
                        let _ = window.eval("window.scrollTo(0, document.body.scrollHeight)");
                        did_scroll += 1;
                        last_len = data.videos.len();
                        sleep(Duration::from_millis(750)).await;
                        continue;
                    }
                    if data.videos.len() == last_len || stable >= 1 {
                        let name = if !data.name.is_empty() {
                            data.name
                        } else {
                            channel_name.to_owned()
                        };
                        return Ok(ChannelPage {
                            platform: "VK Видео".into(),
                            id: channel_id.to_owned(),
                            name,
                            url: if data.url.starts_with("https://") {
                                data.url
                            } else {
                                target_url.clone()
                            },
                            avatar: data.avatar,
                            description: String::new(),
                            subscribers: None,
                            total_videos: None,
                            has_more: data.videos.len() >= 18 * page && page < 5,
                            videos: data.videos,
                            seasons: Vec::new(),
                            dubs: Vec::new(),
                            active_dub: String::new(),
                        });
                    }
                    last_len = data.videos.len();
                    stable += 1;
                }
            }
        }
    })
    .await;

    let _ = window.destroy();
    match result {
        Ok(page_data) => page_data,
        Err(_) => bail!("Не удалось загрузить видео канала VK Видео."),
    }
}
use tauri::{Manager, PhysicalPosition, PhysicalSize, Rect};
#[derive(serde::Deserialize)]
pub struct Area {
    x: i32,
    y: i32,
    width: u32,
    height: u32,
}

#[tauri::command]
pub async fn vk_open(
    window: tauri::Window,
    id: String,
    area: Area,
    start: u64,
) -> Result<String, String> {
    canonical("VK Видео", &id).map_err(|e| e.to_string())?;
    let (owner, video) = id.split_once('_').ok_or("Некорректная ссылка VK")?;
    let url =
        format!("https://vkvideo.ru/video_ext.php?oid={owner}&id={video}&autoplay=1&t={start}s")
            .parse()
            .map_err(|_| "Ошибка адреса")?;
    let label = format!("player-{}", Uuid::new_v4().simple());
    let builder = tauri::webview::WebviewBuilder::new(&label, WebviewUrl::External(url))
        .on_navigation(|url| url.scheme() == "https" && url.host_str() == Some("vkvideo.ru"))
        .on_new_window(|_, _| tauri::webview::NewWindowResponse::Deny)
        .on_download(|_, _| false);
    window
        .add_child(
            builder,
            PhysicalPosition::new(area.x, area.y),
            PhysicalSize::new(area.width, area.height),
        )
        .map_err(|e| e.to_string())?;
    Ok(label)
}
fn player(app: &tauri::AppHandle, label: &str) -> Option<tauri::Webview> {
    if !label.starts_with("player-") {
        return None;
    }
    app.get_webview(label)
}
#[tauri::command]
pub async fn vk_position(app: tauri::AppHandle, label: String, area: Option<Area>) {
    if let Some(view) = player(&app, &label) {
        if let Some(a) = area {
            let _ = view.set_bounds(Rect {
                position: PhysicalPosition::new(a.x, a.y).into(),
                size: PhysicalSize::new(a.width, a.height).into(),
            });
            let _ = view.show();
        } else {
            let _ = view.hide();
        }
    }
}
#[tauri::command]
pub async fn vk_status(app: tauri::AppHandle, label: String) -> Result<serde_json::Value, String> {
    let view = player(&app, &label).ok_or("Плеер закрыт")?;
    let (tx, mut rx) = tokio::sync::mpsc::channel(1);
    view.eval_with_callback(r#"(()=>{const v=[...document.querySelectorAll('video')].find(v=>v.readyState>0);return {title:document.title,time:v?.currentTime,duration:v?.duration,paused:v?.paused,ended:v?.ended,caption:[...(v?.textTracks||[])].flatMap(t=>[...(t.activeCues||[])].map(c=>c.text)).join(" ")}})()"#,move |json|{let _=tx.try_send(json);}).map_err(|e|e.to_string())?;
    let raw = timeout(Duration::from_secs(2), rx.recv())
        .await
        .ok()
        .flatten()
        .unwrap_or_default();
    Ok(serde_json::from_str(&raw).unwrap_or_default())
}
#[tauri::command]
pub async fn vk_close(app: tauri::AppHandle, label: String) {
    if let Some(view) = player(&app, &label) {
        let _ = view.close();
    }
}
#[tauri::command]
pub async fn vk_toggle(app: tauri::AppHandle, label: String) {
    if let Some(view) = player(&app, &label) {
        let _=view.eval("(()=>{const v=[...document.querySelectorAll('video')].find(v=>v.readyState>0);if(v)v.paused?v.play():v.pause()})()");
    }
}

#[derive(serde::Deserialize)]
struct VkStreamItem {
    height: u64,
    url: String,
}

#[derive(serde::Deserialize)]
struct VkExtractRaw {
    #[serde(default)]
    title: String,
    #[serde(default)]
    channel: String,
    #[serde(default)]
    thumbnail: String,
    #[serde(default)]
    description: String,
    #[serde(default)]
    duration: f64,
    #[serde(default)]
    hls: String,
    #[serde(default)]
    streams: Vec<VkStreamItem>,
    #[serde(default)]
    subtitle: String,
}

pub async fn extract_stream(
    app: &tauri::AppHandle,
    id: &str,
    proxy: &Proxy,
) -> Result<serde_json::Value> {
    canonical("VK Видео", id)?;
    let (owner, video) = id
        .split_once('_')
        .ok_or_else(|| anyhow::anyhow!("Некорректная ссылка VK"))?;
    let url = format!("https://vkvideo.ru/video_ext.php?oid={owner}&id={video}&autoplay=0")
        .parse::<reqwest::Url>()?;
    let window = WebviewWindowBuilder::new(
        app,
        format!("vk-res-{}", Uuid::new_v4().simple()),
        WebviewUrl::External(url),
    )
    .inner_size(640., 360.)
    .visible(false)
    .focused(false)
    .skip_taskbar(true)
    .on_navigation(|url| {
        url.scheme() == "https"
            && matches!(
                url.host_str(),
                Some("vkvideo.ru" | "vk.com" | "vk.ru" | "login.vk.ru" | "login.vk.com")
            )
    })
    .on_new_window(|_, _| tauri::webview::NewWindowResponse::Deny)
    .on_download(|_, _| false)
    .build()?;

    let result = timeout(Duration::from_secs(10), async {
        loop {
            sleep(Duration::from_millis(320)).await;
            if app.get_webview_window(window.label()).is_none() {
                bail!("Не удалось получить поток VK")
            }
            let (send, mut recv) = tokio::sync::mpsc::channel(1);
            window.eval_with_callback(include_str!("vk_extract.js"), move |json| {
                let _ = send.try_send(json);
            })?;
            if let Some(raw) = recv.recv().await {
                if let Ok(parsed) = serde_json::from_str::<VkExtractRaw>(&raw) {
                    let referer = Some("https://vkvideo.ru/".to_owned());
                    let streams: Vec<serde_json::Value> = parsed
                        .streams
                        .into_iter()
                        .filter(|s| s.url.starts_with("https://") || s.url.starts_with("http://"))
                        .map(|s| {
                            serde_json::json!({
                                "height": s.height,
                                "url": proxy.register_with_referer(&s.url, referer.clone()),
                                "audio": serde_json::Value::Null
                            })
                        })
                        .collect();
                    let hls = if !parsed.hls.is_empty() {
                        Some(proxy.register_with_referer(&parsed.hls, referer.clone()))
                    } else {
                        None
                    };
                    if hls.is_some() || !streams.is_empty() {
                        let subtitle = if parsed.subtitle.starts_with("https://") {
                            Some(proxy.register_with_referer(&parsed.subtitle, referer))
                        } else {
                            None
                        };
                        return Ok(serde_json::json!({
                            "streams": streams,
                            "hls": hls,
                            "subtitle": subtitle,
                            "description": parsed.description,
                            "title": if parsed.title.is_empty() { serde_json::Value::Null } else { serde_json::json!(parsed.title) },
                            "channel": if parsed.channel.is_empty() { serde_json::Value::Null } else { serde_json::json!(parsed.channel) },
                            "channel_id": owner,
                            "thumbnail": if parsed.thumbnail.starts_with("https://") { serde_json::json!(parsed.thumbnail) } else { serde_json::Value::Null },
                            "duration": parsed.duration
                        }));
                    }
                }
            }
        }
    })
    .await;

    let _ = window.destroy();
    match result {
        Ok(v) => v,
        Err(_) => bail!("Не удалось извлечь прямой поток VK Видео"),
    }
}

#[tauri::command]
pub async fn vk_login(app: tauri::AppHandle) -> Result<(), String> {
    if let Some(existing) = app.get_webview_window("vk-login") {
        let _ = existing.show();
        let _ = existing.set_focus();
        return Ok(());
    }
    let url = reqwest::Url::parse("https://vkvideo.ru/").map_err(|e| e.to_string())?;
    WebviewWindowBuilder::new(&app, "vk-login", WebviewUrl::External(url))
        .inner_size(980., 720.)
        .title("VK Видео — вход в аккаунт")
        .center()
        .on_navigation(|url| {
            url.scheme() == "https"
                && matches!(
                    url.host_str(),
                    Some(
                        "vkvideo.ru"
                            | "vk.com"
                            | "vk.ru"
                            | "login.vk.ru"
                            | "login.vk.com"
                            | "id.vk.com"
                            | "id.vk.ru"
                            | "oauth.vk.com"
                            | "oauth.vk.ru"
                    )
                )
        })
        .on_new_window(|_, _| tauri::webview::NewWindowResponse::Deny)
        .on_download(|_, _| false)
        .build()
        .map_err(|e| e.to_string())?;
    Ok(())
}
