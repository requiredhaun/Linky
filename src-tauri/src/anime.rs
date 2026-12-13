use crate::{
    providers::{canonical, ChannelPage, SeasonInfo, Video},
    proxy::Proxy,
};
use anyhow::{anyhow, bail, Result};
use base64::{engine::general_purpose, Engine};
use reqwest::Client;
use serde_json::{json, Value};
use std::{
    collections::{BTreeMap, HashMap, HashSet},
    sync::{LazyLock, Mutex},
    time::{Duration, Instant},
};
use tauri::{Manager, WebviewUrl, WebviewWindowBuilder};
use tokio::time::{sleep, timeout};
use uuid::Uuid;

const UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36";

fn fix_url(raw: &str) -> String {
    let s = raw.trim();
    if s.starts_with("//") {
        format!("https:{s}")
    } else if s.starts_with("http://") || s.starts_with("https://") {
        s.to_owned()
    } else {
        String::new()
    }
}

fn yani_poster(p: &Value) -> String {
    [&p["big"], &p["medium"], &p["fullsize"], &p["small"]]
        .into_iter()
        .find_map(Value::as_str)
        .map(fix_url)
        .unwrap_or_default()
}

pub fn parse_yani_card(r: &Value) -> Option<Video> {
    let aid = r["anime_id"].as_u64()?;
    let name = r["title"].as_str()?.trim();
    if name.is_empty() {
        return None;
    }
    let year = r["year"].as_u64();
    let kind = r["type"]["shortname"]
        .as_str()
        .or(r["type"]["name"].as_str())
        .unwrap_or_default();
    let title = match (year, !kind.is_empty()) {
        (Some(y), true) => format!("{name} ({y}) · {kind}"),
        (Some(y), false) => format!("{name} ({y})"),
        _ => name.to_owned(),
    };
    let poster = yani_poster(&r["poster"]);
    let slug = r["anime_url"].as_str().unwrap_or_default();
    let url = if !slug.is_empty() {
        format!("https://site.yummyani.me/catalog/item/{slug}")
    } else {
        format!("https://site.yummyani.me/catalog/item/{aid}")
    };
    Some(Video {
        platform: "Аниме".into(),
        id: format!("y{aid}_0"),
        url: url.clone(),
        title,
        channel: name.to_owned(),
        channel_id: format!("y{aid}"),
        channel_url: url,
        channel_avatar: poster.clone(),
        thumbnail: poster,
        duration: 24.0 * 60.0,
    })
}

pub async fn search_yani(
    client: &Client,
    query: &str,
    count: usize,
    page: usize,
) -> Result<Vec<Video>> {
    let offset = page.saturating_sub(1) * count;
    let res: Value = client
        .get("https://api.yani.tv/search")
        .header("User-Agent", UA)
        .header("Accept", "application/json")
        .query(&[
            ("q", query),
            ("limit", &count.to_string()),
            ("offset", &offset.to_string()),
        ])
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    Ok(res["response"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(parse_yani_card)
        .collect())
}

pub async fn catalog(
    client: &Client,
    sort: &str,
    page: usize,
    count: usize,
) -> Result<Vec<Video>> {
    let page = page.max(1);
    let count = count.clamp(10, 40);
    if sort == "aniliberty" {
        let res: Value = client
            .get("https://aniliberty.top/api/v1/anime/catalog/releases")
            .query(&[("limit", &count.to_string()), ("page", &page.to_string())])
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        let arr = res["data"].as_array().cloned().unwrap_or_default();
        return Ok(arr
            .iter()
            .filter_map(crate::providers::parse_anime_release_card)
            .collect());
    }
    let offset = (page - 1) * count;
    let mut query: Vec<(&str, String)> = vec![
        ("offset", offset.to_string()),
        ("limit", count.to_string()),
    ];
    match sort {
        "views" => query.push(("sort", "views".into())),
        "year" => query.push(("sort", "year".into())),
        "ongoing" => {
            query.push(("status", "ongoing".into()));
            query.push(("sort", "views".into()));
        }
        _ => query.push(("sort", "top".into())),
    }
    let res: Value = client
        .get("https://api.yani.tv/anime")
        .header("User-Agent", UA)
        .header("Accept", "application/json")
        .query(&query)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    Ok(res["response"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(parse_yani_card)
        .collect())
}

fn parse_ep_num(s: &str) -> f64 {
    s.trim()
        .replace(',', ".")
        .split(|c: char| !c.is_ascii_digit() && c != '.')
        .find(|p| !p.is_empty())
        .and_then(|p| p.parse::<f64>().ok())
        .unwrap_or(9999.0)
}

fn is_kodik_url(url: &str) -> bool {
    let low = url.to_ascii_lowercase();
    low.contains("kodik") || low.contains("aniqit")
}

fn collect_dubs_and_episodes(
    videos_arr: &[Value],
    aid: &str,
    title_main: &str,
    poster: &str,
    ch_url: &str,
    wanted_dub: &str,
) -> (Vec<String>, String, Vec<Video>) {
    // Group videos by dubbing; within each dubbing deduplicate by episode number, preferring Kodik
    let mut by_dub: HashMap<String, Vec<&Value>> = HashMap::new();
    for item in videos_arr {
        let iframe = fix_url(item["iframe_url"].as_str().unwrap_or_default());
        if iframe.is_empty() {
            continue;
        }
        let dub = item["data"]["dubbing"]
            .as_str()
            .unwrap_or("Озвучка")
            .trim()
            .to_owned();
        by_dub.entry(dub).or_default().push(item);
    }

    let mut dub_scores: Vec<(String, usize, bool)> = by_dub
        .iter()
        .map(|(dub, list)| {
            let unique_eps: HashSet<&str> = list
                .iter()
                .filter_map(|v| v["number"].as_str())
                .collect();
            let has_kodik = list
                .iter()
                .any(|v| is_kodik_url(v["iframe_url"].as_str().unwrap_or_default()));
            (dub.clone(), unique_eps.len(), has_kodik)
        })
        .collect();
    // Sort: Kodik-backed first, then highest episode count, then name
    dub_scores.sort_by(|a, b| {
        b.2.cmp(&a.2)
            .then_with(|| b.1.cmp(&a.1))
            .then_with(|| a.0.cmp(&b.0))
    });

    let dubs: Vec<String> = dub_scores.iter().map(|d| d.0.clone()).collect();
    let active_dub = if !wanted_dub.is_empty() && by_dub.contains_key(wanted_dub) {
        wanted_dub.to_owned()
    } else {
        dubs.first().cloned().unwrap_or_default()
    };

    let mut ep_map: BTreeMap<(i64, String), &Value> = BTreeMap::new();
    if let Some(list) = by_dub.get(&active_dub) {
        for &item in list {
            let num_str = item["number"].as_str().unwrap_or("1").trim().to_owned();
            let sort_key = ((parse_ep_num(&num_str) * 100.0) as i64, num_str.clone());
            let new_is_kodik = is_kodik_url(item["iframe_url"].as_str().unwrap_or_default());
            match ep_map.get(&sort_key) {
                Some(prev) => {
                    let prev_is_kodik =
                        is_kodik_url(prev["iframe_url"].as_str().unwrap_or_default());
                    if new_is_kodik && !prev_is_kodik {
                        ep_map.insert(sort_key, item);
                    }
                }
                None => {
                    ep_map.insert(sort_key, item);
                }
            }
        }
    }

    let episodes: Vec<Video> = ep_map
        .into_values()
        .filter_map(|item| {
            let vid = item["video_id"].as_u64()?;
            let num = item["number"].as_str().unwrap_or("1").trim();
            let dur = item["duration"].as_f64().unwrap_or(0.0);
            Some(Video {
                platform: "Аниме".into(),
                id: format!("y{aid}_{vid}"),
                url: ch_url.to_owned(),
                title: format!("{title_main} — Серия {num}"),
                channel: title_main.to_owned(),
                channel_id: format!("y{aid}"),
                channel_url: ch_url.to_owned(),
                channel_avatar: poster.to_owned(),
                thumbnail: poster.to_owned(),
                duration: dur,
            })
        })
        .collect();

    (dubs, active_dub, episodes)
}

fn parse_viewing_order(detail: &Value) -> Vec<SeasonInfo> {
    let mut seasons = Vec::new();
    let mut seen = HashSet::new();
    for item in detail["viewing_order"]
        .as_array()
        .into_iter()
        .flatten()
    {
        let Some(id) = item["anime_id"].as_u64() else {
            continue;
        };
        if !seen.insert(id) {
            continue;
        }
        let name = item["title"]
            .as_str()
            .unwrap_or("Сезон")
            .trim()
            .to_owned();
        let kind = item["type"]["shortname"]
            .as_str()
            .or(item["type"]["name"].as_str())
            .unwrap_or_default()
            .to_owned();
        seasons.push(SeasonInfo {
            id: format!("y{id}"),
            name,
            year: item["year"].as_u64(),
            kind,
            episodes: None,
        });
    }
    seasons
}

static YANI_CACHE: LazyLock<Mutex<Vec<(String, Instant, Value, Vec<Value>)>>> =
    LazyLock::new(|| Mutex::new(Vec::new()));
static KODIK_ENDPOINTS: LazyLock<Mutex<HashMap<String, String>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

async fn fetch_yani_bundle(client: &Client, aid: &str) -> Result<(Value, Vec<Value>)> {
    {
        let mut cache = YANI_CACHE.lock().unwrap();
        cache.retain(|(_, at, _, _)| at.elapsed() < Duration::from_secs(180));
        if let Some((_, _, detail, videos)) = cache.iter().find(|(k, _, _, _)| k == aid) {
            return Ok((detail.clone(), videos.clone()));
        }
    }
    let (detail_res, videos_res) = tokio::join!(
        client
            .get(format!("https://api.yani.tv/anime/{aid}"))
            .header("User-Agent", UA)
            .header("Accept", "application/json")
            .send(),
        client
            .get(format!("https://api.yani.tv/anime/{aid}/videos"))
            .header("User-Agent", UA)
            .header("Accept", "application/json")
            .send()
    );
    let detail_json: Value = detail_res?.error_for_status()?.json().await?;
    let detail = detail_json["response"].clone();
    let videos_json: Value = match videos_res {
        Ok(r) if r.status().is_success() => r.json().await.unwrap_or(Value::Null),
        _ => Value::Null,
    };
    let videos_arr = videos_json["response"]
        .as_array()
        .cloned()
        .unwrap_or_default();
    if !videos_arr.is_empty() {
        let mut cache = YANI_CACHE.lock().unwrap();
        cache.retain(|(k, _, _, _)| k != aid);
        while cache.len() >= 24 {
            cache.remove(0);
        }
        cache.push((aid.to_owned(), Instant::now(), detail.clone(), videos_arr.clone()));
    }
    Ok((detail, videos_arr))
}

pub async fn yani_channel(
    client: &Client,
    raw_id: &str,
    channel_name: &str,
    dub_filter: &str,
) -> Result<ChannelPage> {
    let aid = raw_id.trim().trim_start_matches('y');
    if aid.is_empty() || !aid.bytes().all(|b| b.is_ascii_digit()) {
        bail!("Некорректный ID аниме")
    }
    let (detail, videos_arr) = fetch_yani_bundle(client, aid).await?;
    let detail = &detail;

    let title_main = detail["title"]
        .as_str()
        .filter(|s| !s.is_empty())
        .unwrap_or(channel_name)
        .to_owned();
    let poster = yani_poster(&detail["poster"]);
    let slug = detail["anime_url"].as_str().unwrap_or_default();
    let ch_url = if !slug.is_empty() {
        format!("https://site.yummyani.me/catalog/item/{slug}")
    } else {
        format!("https://site.yummyani.me/catalog/item/{aid}")
    };

    let seasons = parse_viewing_order(detail);
    let (dubs, active_dub, episodes) = collect_dubs_and_episodes(
        &videos_arr,
        aid,
        &title_main,
        &poster,
        &ch_url,
        dub_filter,
    );
    let total = episodes.len() as u64;

    Ok(ChannelPage {
        platform: "Аниме".into(),
        id: format!("y{aid}"),
        name: title_main,
        url: ch_url,
        avatar: poster,
        description: detail["description"]
            .as_str()
            .unwrap_or_default()
            .to_owned(),
        subscribers: detail["views"].as_u64(),
        total_videos: Some(total),
        videos: episodes,
        has_more: false,
        seasons,
        dubs,
        active_dub,
    })
}

fn url_unescape(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(h), Some(l)) = (
                (bytes[i + 1] as char).to_digit(16),
                (bytes[i + 2] as char).to_digit(16),
            ) {
                out.push(((h << 4) | l) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}
fn rot_alpha(s: &str, shift: u8) -> String {
    s.bytes()
        .map(|b| match b {
            b'A'..=b'Z' => b'A' + (b - b'A' + shift) % 26,
            b'a'..=b'z' => b'a' + (b - b'a' + shift) % 26,
            _ => b,
        } as char)
        .collect()
}

fn decode_kodik_src(src: &str) -> Option<String> {
    let trimmed = src.trim();
    if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        return Some(trimmed.to_owned());
    }
    if trimmed.starts_with("//") {
        return Some(format!("https:{trimmed}"));
    }
    for shift in 0..26u8 {
        let rotated = rot_alpha(trimmed, shift);
        let decoded = general_purpose::STANDARD
            .decode(&rotated)
            .or_else(|_| general_purpose::STANDARD_NO_PAD.decode(&rotated));
        if let Ok(bytes) = decoded {
            if let Ok(text) = String::from_utf8(bytes) {
                if text.contains(".m3u8") || text.contains("://") || text.starts_with("//") {
                    return Some(fix_url(&text));
                }
            }
        }
    }
    None
}

async fn extract_kodik_hls(
    client: &Client,
    iframe_url: &str,
    proxy: &Proxy,
) -> Result<(Vec<Value>, String)> {
    let url = fix_url(iframe_url);
    let parsed = reqwest::Url::parse(&url)?;
    let host = parsed
        .host_str()
        .ok_or_else(|| anyhow!("Неверный адрес плеера"))?
        .to_owned();
    let html = client
        .get(&url)
        .header("User-Agent", UA)
        .header("Referer", "https://site.yummyani.me/")
        .send()
        .await?
        .error_for_status()?
        .text()
        .await?;

    let up_re = regex::Regex::new(r#"urlParams\s*=\s*'([^']+)'"#)?;
    let up_raw = up_re
        .captures(&html)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str())
        .ok_or_else(|| anyhow!("Kodik не вернул параметры потока"))?;
    let up: Value = serde_json::from_str(up_raw)?;

    let grab = |pat: &str| -> Option<String> {
        regex::Regex::new(pat)
            .ok()?
            .captures(&html)?
            .get(1)
            .map(|m| m.as_str().to_owned())
    };
    let vtype = grab(r#"(?:vInfo|videoInfo)\.type\s*=\s*['"]([^'"]+)['"]"#)
        .or_else(|| grab(r#"\btype\s*=\s*['"](seria|video)['"]"#))
        .ok_or_else(|| anyhow!("Нет типа видео Kodik"))?;
    let vhash = grab(r#"(?:vInfo|videoInfo)\.hash\s*=\s*['"]([^'"]+)['"]"#)
        .ok_or_else(|| anyhow!("Нет хэша Kodik"))?;
    let vid = grab(r#"(?:vInfo|videoInfo)\.id\s*=\s*['"]([^'"]+)['"]"#)
        .or_else(|| grab(r#"\bvideoId\s*=\s*['"]([^'"]+)['"]"#))
        .ok_or_else(|| anyhow!("Нет ID видео Kodik"))?;

    let js_path = grab(r#"(/assets/js/app\.player_single\.[a-f0-9]+\.js)"#);
    let ep_cache_key = format!("{host}:{}", js_path.as_deref().unwrap_or(""));
    let mut endpoint = KODIK_ENDPOINTS
        .lock()
        .unwrap()
        .get(&ep_cache_key)
        .cloned()
        .unwrap_or_else(|| "/ftor".to_owned());

    let ref_decoded = url_unescape(up["ref"].as_str().unwrap_or(""));
    let form = [
        ("d", up["d"].as_str().unwrap_or("site.yummyani.me")),
        ("d_sign", up["d_sign"].as_str().unwrap_or("")),
        ("pd", up["pd"].as_str().unwrap_or(&host)),
        ("pd_sign", up["pd_sign"].as_str().unwrap_or("")),
        ("ref", ref_decoded.as_str()),
        ("ref_sign", up["ref_sign"].as_str().unwrap_or("")),
        ("bad_user", "false"),
        ("cdn_is_working", "true"),
        ("type", &vtype),
        ("hash", &vhash),
        ("id", &vid),
    ];

    // Fast path: POST directly to cached endpoint ("/ftor") without downloading the ~1 MB JS bundle.
    // Only download app.player_single.*.js if the endpoint moved (404/405).
    let mut post_resp = client
        .post(format!("https://{host}{endpoint}"))
        .header("User-Agent", UA)
        .header("Origin", format!("https://{host}"))
        .header("Referer", &url)
        .header("X-Requested-With", "XMLHttpRequest")
        .form(&form)
        .send()
        .await?;

    if matches!(post_resp.status().as_u16(), 404 | 405) {
        if let Some(ref jsp) = js_path {
            if let Ok(resp) = client
                .get(format!("https://{host}{jsp}"))
                .header("User-Agent", UA)
                .send()
                .await
            {
                if let Ok(js) = resp.text().await {
                    if let Some(b64) = regex::Regex::new(r#"url:\s*atob\("([^"]+)"\)"#)
                        .ok()
                        .and_then(|r| r.captures(&js))
                        .and_then(|c| c.get(1))
                        .map(|m| m.as_str())
                    {
                        if let Ok(bytes) = general_purpose::STANDARD.decode(b64) {
                            if let Ok(ep) = String::from_utf8(bytes) {
                                if ep.starts_with('/') && ep != endpoint {
                                    endpoint = ep;
                                    KODIK_ENDPOINTS
                                        .lock()
                                        .unwrap()
                                        .insert(ep_cache_key.clone(), endpoint.clone());
                                    post_resp = client
                                        .post(format!("https://{host}{endpoint}"))
                                        .header("User-Agent", UA)
                                        .header("Origin", format!("https://{host}"))
                                        .header("Referer", &url)
                                        .header("X-Requested-With", "XMLHttpRequest")
                                        .form(&form)
                                        .send()
                                        .await?;
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    let data: Value = post_resp.error_for_status()?.json().await?;

    let links = data["links"]
        .as_object()
        .ok_or_else(|| anyhow!("Kodik не вернул ссылки на видео"))?;

    let referer = Some(format!("https://{host}/"));
    let mut levels: Vec<(u64, Value)> = Vec::new();
    for (q_str, arr) in links {
        let height = q_str.parse::<u64>().unwrap_or(0);
        if height == 0 {
            continue;
        }
        let Some(src) = arr
            .as_array()
            .and_then(|a| a.first())
            .and_then(|item| item["src"].as_str())
        else {
            continue;
        };
        if let Some(decoded_url) = decode_kodik_src(src) {
            if !decoded_url.is_empty() {
                levels.push((
                    height,
                    json!({
                        "height": height,
                        "url": proxy.register_with_referer(&decoded_url, referer.clone()),
                        "hls": true
                    }),
                ));
            }
        }
    }
    levels.sort_by(|a, b| b.0.cmp(&a.0));
    let hls_levels: Vec<Value> = levels.into_iter().map(|(_, v)| v).collect();
    let primary = hls_levels
        .first()
        .and_then(|v| v["url"].as_str())
        .map(str::to_owned)
        .ok_or_else(|| anyhow!("Не удалось расшифровать поток Kodik"))?;
    Ok((hls_levels, primary))
}

async fn extract_iframe_webview(
    app: &tauri::AppHandle,
    iframe_url: &str,
    proxy: &Proxy,
) -> Result<String> {
    let url = fix_url(iframe_url);
    let parsed = reqwest::Url::parse(&url)?;
    let referer = parsed
        .host_str()
        .map(|h| format!("https://{h}/"));
    let window = WebviewWindowBuilder::new(
        app,
        format!("anime-res-{}", Uuid::new_v4().simple()),
        WebviewUrl::External(parsed),
    )
    .inner_size(640., 360.)
    .visible(false)
    .focused(false)
    .skip_taskbar(true)
    .on_new_window(|_, _| tauri::webview::NewWindowResponse::Deny)
    .on_download(|_, _| false)
    .build()?;

    let probe = r#"(()=>{try{const v=document.querySelector('video');if(v?.currentSrc&&v.currentSrc.startsWith('http'))return v.currentSrc;const rs=performance.getEntriesByType('resource')||[];for(const r of rs){const n=String(r.name||'');if(n.includes('.m3u8')&&n.startsWith('http'))return n;}return '';}catch{return '';}})()"#;

    let result = timeout(Duration::from_secs(9), async {
        loop {
            sleep(Duration::from_millis(450)).await;
            if app.get_webview_window(window.label()).is_none() {
                bail!("Не удалось получить поток аниме")
            }
            let (tx, mut rx) = tokio::sync::mpsc::channel(1);
            window.eval_with_callback(probe, move |val| {
                let _ = tx.try_send(val);
            })?;
            if let Some(raw) = rx.recv().await {
                if let Ok(found) = serde_json::from_str::<String>(&raw) {
                    if found.starts_with("http") {
                        return Ok(proxy.register_with_referer(&found, referer.clone()));
                    }
                }
            }
        }
    })
    .await;

    let _ = window.destroy();
    match result {
        Ok(u) => u,
        Err(_) => bail!("Не удалось извлечь прямой поток для этой озвучки. Попробуйте другую озвучку."),
    }
}

pub async fn yani_resolve(
    app: &tauri::AppHandle,
    client: &Client,
    id: &str,
    proxy: &Proxy,
) -> Result<Value> {
    canonical("Аниме", id)?;
    let rest = id.trim_start_matches('y');
    let mut parts = rest.split('_');
    let aid = parts.next().unwrap_or_default();
    let wanted_vid = parts.next().and_then(|s| s.parse::<u64>().ok()).unwrap_or(0);

    let (detail_val, videos_arr) = fetch_yani_bundle(client, aid).await?;
    let detail = &detail_val;
    if videos_arr.is_empty() {
        bail!("Серии для этого аниме пока недоступны")
    }

    let title_main = detail["title"]
        .as_str()
        .unwrap_or("Аниме")
        .to_owned();
    let poster = yani_poster(&detail["poster"]);
    let slug = detail["anime_url"].as_str().unwrap_or_default();
    let ch_url = if !slug.is_empty() {
        format!("https://site.yummyani.me/catalog/item/{slug}")
    } else {
        format!("https://site.yummyani.me/catalog/item/{aid}")
    };

    let chosen_item = if wanted_vid > 0 {
        videos_arr
            .iter()
            .find(|v| v["video_id"].as_u64() == Some(wanted_vid))
    } else {
        None
    };

    let wanted_dub = chosen_item
        .and_then(|v| v["data"]["dubbing"].as_str())
        .unwrap_or_default();

    let (dubs, active_dub, episodes) = collect_dubs_and_episodes(
        &videos_arr,
        aid,
        &title_main,
        &poster,
        &ch_url,
        wanted_dub,
    );

    let target_item = chosen_item
        .or_else(|| {
            let first_vid = episodes
                .first()
                .and_then(|e| e.id.split('_').nth(1))
                .and_then(|s| s.parse::<u64>().ok())?;
            videos_arr
                .iter()
                .find(|v| v["video_id"].as_u64() == Some(first_vid))
        })
        .ok_or_else(|| anyhow!("Серия не найдена"))?;

    let ep_num = target_item["number"].as_str().unwrap_or("1").trim();
    let vid_id = target_item["video_id"].as_u64().unwrap_or(0);
    let iframe_url = fix_url(target_item["iframe_url"].as_str().unwrap_or_default());

    let (hls_levels, primary_hls) = if is_kodik_url(&iframe_url) {
        match extract_kodik_hls(client, &iframe_url, proxy).await {
            Ok(res) => res,
            Err(_) => {
                let hls = extract_iframe_webview(app, &iframe_url, proxy).await?;
                (Vec::new(), hls)
            }
        }
    } else {
        // Prefer a Kodik mirror for the exact same episode & dubbing if available
        let kodik_alt = videos_arr.iter().find(|v| {
            v["number"].as_str().map(str::trim) == Some(ep_num)
                && v["data"]["dubbing"].as_str() == Some(active_dub.as_str())
                && is_kodik_url(v["iframe_url"].as_str().unwrap_or_default())
        });
        if let Some(alt) = kodik_alt {
            match extract_kodik_hls(
                client,
                alt["iframe_url"].as_str().unwrap_or_default(),
                proxy,
            )
            .await
            {
                Ok(res) => res,
                Err(_) => {
                    let hls = extract_iframe_webview(app, &iframe_url, proxy).await?;
                    (Vec::new(), hls)
                }
            }
        } else {
            let hls = extract_iframe_webview(app, &iframe_url, proxy).await?;
            (Vec::new(), hls)
        }
    };

    let mut skip_segments = Vec::new();
    for (field, cat) in [("opening", "intro"), ("ending", "outro")] {
        if let (Some(t), Some(len)) = (
            target_item["skips"][field]["time"].as_f64(),
            target_item["skips"][field]["length"].as_f64(),
        ) {
            if len > 2.0 {
                skip_segments.push(json!({"segment": [t, t + len], "category": cat}));
            }
        }
    }

    let seasons = parse_viewing_order(detail);
    // Build instant dub-switch list for the current episode number so switching dubs
    // stays on the exact same episode and playback timestamp!
    let mut dub_switches = Vec::new();
    for dub_name in &dubs {
        let same_ep = videos_arr
            .iter()
            .filter(|v| {
                v["data"]["dubbing"].as_str().map(str::trim) == Some(dub_name.as_str())
                    && v["number"].as_str().map(str::trim) == Some(ep_num)
            })
            .max_by_key(|v| is_kodik_url(v["iframe_url"].as_str().unwrap_or_default()));
        let fallback_ep = videos_arr
            .iter()
            .filter(|v| v["data"]["dubbing"].as_str().map(str::trim) == Some(dub_name.as_str()))
            .max_by_key(|v| is_kodik_url(v["iframe_url"].as_str().unwrap_or_default()));
        if let Some(found) = same_ep.or(fallback_ep) {
            if let Some(svid) = found["video_id"].as_u64() {
                dub_switches.push(json!({
                    "dub": dub_name,
                    "id": format!("y{aid}_{svid}"),
                    "same_episode": same_ep.is_some()
                }));
            }
        }
    }

    proxy.prefetch(&primary_hls);
    Ok(json!({
        "hls": primary_hls,
        "hls_levels": hls_levels,
        "skip_segments": skip_segments,
        "episodes": episodes,
        "seasons": seasons,
        "dubs": dubs,
        "dub_switches": dub_switches,
        "active_dub": active_dub,
        "resolved_id": format!("y{aid}_{vid_id}"),
        "description": detail["description"],
        "title": format!("{title_main} — Серия {ep_num}"),
        "channel": title_main,
        "channel_id": format!("y{aid}"),
        "channel_url": ch_url,
        "channel_avatar": poster,
        "thumbnail": poster,
        "duration": target_item["duration"].as_f64().unwrap_or(0.0)
    }))
}
