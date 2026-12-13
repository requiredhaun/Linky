use crate::{binary, proxy::Proxy, store::CookieSource};
use anyhow::{anyhow, bail, Result};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::time::{Duration, Instant};
use std::sync::Mutex;

#[derive(Clone, Serialize, Deserialize)]
pub struct Video {
    pub platform: String,
    pub id: String,
    pub url: String,
    pub title: String,
    pub channel: String,
    #[serde(default)]
    pub channel_id: String,
    #[serde(default)]
    pub channel_url: String,
    #[serde(default)]
    pub channel_avatar: String,
    pub thumbnail: String,
    pub duration: f64,
}
#[derive(Clone, Serialize, Deserialize)]
pub struct SeasonInfo {
    pub id: String,
    pub name: String,
    pub year: Option<u64>,
    pub kind: String,
    pub episodes: Option<u64>,
}
#[derive(Clone, Serialize, Deserialize)]
pub struct ChannelPage {
    pub platform: String,
    pub id: String,
    pub name: String,
    pub url: String,
    pub avatar: String,
    pub description: String,
    pub subscribers: Option<u64>,
    pub total_videos: Option<u64>,
    pub videos: Vec<Video>,
    pub has_more: bool,
    #[serde(default)]
    pub seasons: Vec<SeasonInfo>,
    #[serde(default)]
    pub dubs: Vec<String>,
    #[serde(default)]
    pub active_dub: String,
}
pub fn canonical(platform: &str, id: &str) -> Result<String> {
    let valid = match platform {
        "Rutube" => id.len() == 32 && id.bytes().all(|c| c.is_ascii_hexdigit()),
        "YouTube" => {
            id.len() == 11
                && id
                    .bytes()
                    .all(|c| c.is_ascii_alphanumeric() || b"_-".contains(&c))
        }
        "VK Видео" => regex::Regex::new(r"^-?\d+_\d+$")?.is_match(id),
        "Аниме" => regex::Regex::new(r"^(?:y\d+(?:_\d+)?|\d+(?:_\d+(?:\.\d+)?)?)$")?.is_match(id),
        _ => false,
    };
    if !valid {
        bail!("Проверьте ссылку на видео")
    }
    Ok(match platform {
        "Rutube" => format!("https://rutube.ru/video/{id}/"),
        "YouTube" => format!("https://www.youtube.com/watch?v={id}"),
        "Аниме" => {
            let rid = id.split('_').next().unwrap_or(id);
            if let Some(ya) = rid.strip_prefix('y') {
                format!("https://site.yummyani.me/catalog/item/{ya}")
            } else {
                format!("https://aniliberty.top/anime/releases/release/{rid}")
            }
        }
        _ => format!("https://vkvideo.ru/video{id}"),
    })
}
fn aniliberty_img(path: &str) -> String {
    if path.starts_with("https://") {
        path.to_owned()
    } else if path.starts_with('/') {
        format!("https://aniliberty.top{path}")
    } else {
        String::new()
    }
}
fn strip_ad_params(url: &str) -> String {
    url.replace("isWithVideoAds=1", "isWithVideoAds=0")
        .replace("isWithVideoAdsAlways=1", "isWithVideoAdsAlways=0")
}
fn clean_anime_query(raw: &str) -> String {
    let noise = [
        "серия",
        "серии",
        "серий",
        "сезон",
        "сезона",
        "смотреть",
        "онлайн",
        "озвучка",
        "субтитры",
        "аниме",
        "anime",
        "season",
        "episode",
        "ep",
        "hd",
        "1080p",
        "720p",
        "анилибрия",
        "anilibria",
    ];
    let kept: Vec<&str> = raw
        .split_whitespace()
        .filter(|w| {
            let low = w
                .trim_matches(|c: char| !c.is_alphanumeric())
                .to_lowercase();
            if low.is_empty() {
                return false;
            }
            if noise.contains(&low.as_str()) {
                return false;
            }
            if low.len() <= 3 && low.chars().all(|c| c.is_ascii_digit()) {
                return false;
            }
            true
        })
        .collect();
    if kept.is_empty() {
        raw.trim().to_owned()
    } else {
        kept.join(" ")
    }
}
pub fn parse_anime_release_card(r: &Value) -> Option<Video> {
    let rid = r["id"].as_u64()?;
    let main_name = r["name"]["main"]
        .as_str()
        .or(r["name"]["english"].as_str())
        .unwrap_or_default();
    if main_name.is_empty() {
        return None;
    }
    let year = r["year"].as_u64();
    let eps = r["episodes_total"].as_u64();
    let kind = r["type"]["description"].as_str().unwrap_or_default();
    let title = match (year, eps) {
        (Some(y), Some(e)) if e > 0 => format!("{main_name} ({y}) · {e} сер."),
        (Some(y), _) if !kind.is_empty() => format!("{main_name} ({y}) · {kind}"),
        (Some(y), _) => format!("{main_name} ({y})"),
        _ => main_name.to_owned(),
    };
    let poster = [
        &r["poster"]["optimized"]["src"],
        &r["poster"]["src"],
        &r["poster"]["preview"],
    ]
    .into_iter()
    .find_map(Value::as_str)
    .map(aniliberty_img)
    .unwrap_or_default();
    let dur = r["average_duration_of_episode"]
        .as_f64()
        .unwrap_or(24.0)
        * 60.0;
    let url = format!("https://aniliberty.top/anime/releases/release/{rid}");
    Some(Video {
        platform: "Аниме".into(),
        id: format!("{rid}_0"),
        url: url.clone(),
        title,
        channel: main_name.to_owned(),
        channel_id: rid.to_string(),
        channel_url: url,
        channel_avatar: poster.clone(),
        thumbnail: poster,
        duration: dur,
    })
}
async fn fetch_anime_seasons(client: &Client, rid: &str) -> Vec<SeasonInfo> {
    let Ok(res) = client
        .get(format!(
            "https://aniliberty.top/api/v1/anime/franchises/release/{rid}"
        ))
        .send()
        .await
    else {
        return Vec::new();
    };
    if !res.status().is_success() {
        return Vec::new();
    }
    let Ok(val) = res.json::<Value>().await else {
        return Vec::new();
    };
    let Some(franchise) = val.as_array().and_then(|a| a.first()) else {
        return Vec::new();
    };
    let mut rels: Vec<&Value> = franchise["franchise_releases"]
        .as_array()
        .map(|a| a.iter().collect())
        .unwrap_or_default();
    rels.sort_by_key(|item| item["sort_order"].as_u64().unwrap_or(999));
    let mut seasons = Vec::new();
    for item in rels {
        let rel = &item["release"];
        let Some(id) = rel["id"].as_u64().or(item["release_id"].as_u64()) else {
            continue;
        };
        let name = rel["name"]["main"]
            .as_str()
            .or(rel["name"]["english"].as_str())
            .unwrap_or("Сезон")
            .to_owned();
        seasons.push(SeasonInfo {
            id: id.to_string(),
            name,
            year: rel["year"].as_u64(),
            kind: rel["type"]["description"]
                .as_str()
                .unwrap_or_default()
                .to_owned(),
            episodes: rel["episodes_total"].as_u64(),
        });
    }
    seasons
}
fn public(v: &Value, allow_restricted: bool, has_cookies: bool) -> bool {
    let age_ok = allow_restricted
        || (v["age_limit"].as_u64().unwrap_or(0) < 18 && v["is_adult"] != true);
    let hidden_ok = has_cookies || v["is_hidden"] != true;
    age_ok && hidden_ok && v["is_deleted"] != true && v["is_paid"] != true
}
fn video(source: &str, v: &Value, allow_restricted: bool, has_cookies: bool) -> Result<Video> {
    if !public(v, allow_restricted, has_cookies) {
        bail!("Видео недоступно")
    }
    let id = v["id"].as_str().unwrap_or_default().to_owned();
    let url = canonical(source, &id)?;
    let title = v["title"]
        .as_str()
        .ok_or_else(|| anyhow!("Нет названия"))?
        .to_owned();
    let channel = [&v["author"]["name"], &v["channel"], &v["uploader"]]
        .into_iter()
        .find_map(Value::as_str)
        .unwrap_or_default()
        .to_owned();
    let channel_id = if source == "Rutube" {
        v["author"]["id"]
            .as_u64()
            .map(|n| n.to_string())
            .or_else(|| v["author"]["id"].as_str().map(str::to_owned))
            .unwrap_or_default()
    } else if source == "YouTube" {
        [&v["channel_id"], &v["uploader_id"]]
            .into_iter()
            .find_map(Value::as_str)
            .unwrap_or_default()
            .to_owned()
    } else {
        id.split('_').next().unwrap_or_default().to_owned()
    };
    let channel_url = if source == "Rutube" {
        v["author"]["site_url"]
            .as_str()
            .map(str::to_owned)
            .unwrap_or_else(|| {
                if channel_id.is_empty() {
                    String::new()
                } else {
                    format!("https://rutube.ru/channel/{channel_id}/")
                }
            })
    } else if source == "YouTube" {
        [&v["channel_url"], &v["uploader_url"]]
            .into_iter()
            .find_map(Value::as_str)
            .map(str::to_owned)
            .unwrap_or_else(|| {
                if channel_id.starts_with("UC") {
                    format!("https://www.youtube.com/channel/{channel_id}")
                } else {
                    String::new()
                }
            })
    } else {
        v["channel_url"].as_str().unwrap_or_default().to_owned()
    };
    let channel_avatar = v["author"]["avatar_url"]
        .as_str()
        .or_else(|| v["channel_avatar"].as_str())
        .filter(|u| u.starts_with("https://"))
        .unwrap_or_default()
        .to_owned();
    let thumbnail = if source == "YouTube" {
        format!("https://i.ytimg.com/vi/{id}/hqdefault.jpg")
    } else {
        v["thumbnail_url"]
            .as_str()
            .or(v["thumbnail"].as_str())
            .unwrap_or_default()
            .to_owned()
    };
    Ok(Video {
        platform: source.into(),
        id,
        url,
        title,
        channel,
        channel_id,
        channel_url,
        channel_avatar,
        thumbnail,
        duration: v["duration"].as_f64().unwrap_or_default(),
    })
}
pub struct Source<'a> {
    pub app: &'a tauri::AppHandle,
    pub name: &'a str,
    pub client: &'a Client,
    pub cookies: Option<CookieSource>,
    pub safe: bool,
}
pub trait Provider {
    async fn search(
        &self,
        query: &str,
        count: usize,
        lang: &str,
        region: &str,
        page: usize,
    ) -> Result<Vec<Video>>;
    async fn metadata(&self, id: &str) -> Result<Value>;
    async fn resolve_stream(
        &self,
        id: &str,
        proxy: &Proxy,
        codec: &str,
        lang: &str,
    ) -> Result<Value>;
}
async fn extract(
    target: &str,
    flat: bool,
    cookies: Option<&CookieSource>,
    safe: bool,
) -> Result<Value> {
    extract_range(target, flat, None, cookies, safe).await
}

async fn extract_range(
    target: &str,
    flat: bool,
    range: Option<(usize, usize)>,
    cookies: Option<&CookieSource>,
    safe: bool,
) -> Result<Value> {
    let mut cmd = tokio::process::Command::new(binary("yt-dlp"));
    cmd.creation_flags(0x08000000).kill_on_drop(true).args([
        "--ignore-config",
        "--no-warnings",
        "--no-cache-dir",
        "--socket-timeout",
        "10",
        "--retries",
        "1",
        "--js-runtimes",
        "node",
        "-J",
    ]);
    if safe && cookies.is_none() {
        cmd.args(["--age-limit", "17"]);
    }
    if let Some(source) = cookies {
        match source {
            CookieSource::File(path) => {
                cmd.arg("--cookies").arg(path);
            }
            CookieSource::Browser(browser) => {
                cmd.args(["--cookies-from-browser", browser.as_str()]);
            }
        }
    }
    if flat {
        cmd.arg("--flat-playlist");
    } else {
        cmd.arg("--no-playlist");
    }
    if let Some((start, end)) = range {
        cmd.args([
            "--playlist-start",
            &start.to_string(),
            "--playlist-end",
            &end.to_string(),
        ]);
    }
    let out = tokio::time::timeout(
        Duration::from_secs(if flat { 26 } else { 32 }),
        cmd.args(["--", target]).output(),
    )
    .await??;
    if !out.status.success() {
        let msg = String::from_utf8_lossy(&out.stderr);
        if msg.contains("Could not copy")
            || msg.contains("database is locked")
            || msg.contains("DPAPI")
            || msg.contains("could not find") && msg.contains("cookies")
        {
            bail!(
                "Браузер заблокировал базу cookies. Закройте браузер или импортируйте cookies.txt в разделе «Аккаунты и cookies»."
            )
        }
        if msg.contains("Sign in")
            || msg.contains("login")
            || msg.contains("confirm your age")
            || msg.contains("Private video")
            || msg.contains("members-only")
        {
            bail!(
                "Видео требует вход или подтверждение возраста. Подключите cookies в разделе «Аккаунты и cookies»."
            )
        }
        if msg.contains("Failed to resolve")
            || msg.contains("getaddrinfo")
            || msg.contains("timed out")
            || msg.contains("Connection refused")
            || msg.contains("Unable to download")
            || msg.contains("TransportError")
        {
            bail!("YouTube недоступен в текущей сети. Проверьте подключение или VPN.")
        }
        bail!("Не удалось получить видео через yt-dlp. Проверьте обновления.")
    }
    Ok(serde_json::from_slice(&out.stdout)?)
}
async fn fetch_aniliberty_release(client: &Client, rid: &str) -> Result<(Value, Vec<SeasonInfo>)> {
    static AL_CACHE: Mutex<Vec<(String, Instant, Value, Vec<SeasonInfo>)>> = Mutex::new(Vec::new());
    {
        let mut cache = AL_CACHE.lock().unwrap();
        cache.retain(|(_, at, _, _)| at.elapsed() < Duration::from_secs(180));
        if let Some((_, _, rel, seasons)) = cache.iter().find(|(k, _, _, _)| k == rid) {
            return Ok((rel.clone(), seasons.clone()));
        }
    }
    let (rel_res, seasons) = tokio::join!(
        client
            .get(format!("https://aniliberty.top/api/v1/anime/releases/{rid}"))
            .send(),
        fetch_anime_seasons(client, rid)
    );
    let rel: Value = rel_res?.error_for_status()?.json().await?;
    {
        let mut cache = AL_CACHE.lock().unwrap();
        cache.retain(|(k, _, _, _)| k != rid);
        while cache.len() >= 24 {
            cache.remove(0);
        }
        cache.push((rid.to_owned(), Instant::now(), rel.clone(), seasons.clone()));
    }
    Ok((rel, seasons))
}

impl Source<'_> {
    async fn playback_info(&self, id: &str) -> Result<Value> {
        // Only reuse public metadata, never proxy keys (release invalidates those).
        // Consume hits so a retry after an expired signed URL always goes upstream.
        static RECENT: Mutex<Vec<(String, Instant, Value)>> = Mutex::new(Vec::new());
        let cacheable = self.cookies.is_none() && self.safe &&
            matches!(self.name, "Rutube" | "YouTube");
        let key = format!("{}:{id}", self.name);
        if cacheable {
            let mut recent = RECENT.lock().unwrap();
            recent.retain(|(_, at, _)| at.elapsed() < Duration::from_secs(120));
            if let Some(i) = recent.iter().position(|(k, _, _)| k == &key) {
                return Ok(recent.remove(i).2);
            }
        }
        let info = if self.name == "Rutube" {
            self.client
                .get(format!("https://rutube.ru/api/play/options/{id}/?format=json"))
                .send().await?.error_for_status()?.json().await?
        } else {
            self.metadata(id).await?
        };
        if cacheable && public(&info, false, false) && info["is_live"] != true {
            let mut recent = RECENT.lock().unwrap();
            recent.retain(|(k, _, _)| k != &key);
            if recent.len() >= 12 {
                recent.remove(0);
            }
            recent.push((key, Instant::now(), info.clone()));
        }
        Ok(info)
    }
}

impl Provider for Source<'_> {
    async fn metadata(&self, id: &str) -> Result<Value> {
        let url = canonical(self.name, id)?;
        if self.name == "Rutube" {
            return Ok(self
                .client
                .get(format!("https://rutube.ru/api/video/{id}/?format=json"))
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?);
        }
        extract(&url, false, self.cookies.as_ref(), self.safe).await
    }
    async fn search(
        &self,
        query: &str,
        count: usize,
        lang: &str,
        region: &str,
        page: usize,
    ) -> Result<Vec<Video>> {
        let page = page.max(1);
        let has_cookies = self.cookies.is_some();
        let allow_restricted = !self.safe || has_cookies;
        let query = query.trim();
        if query.starts_with("https://") || query.starts_with("http://") {
            if page > 1 {
                return Ok(vec![]);
            }
            if self.name == "VK Видео" {
                if let Ok(url) = reqwest::Url::parse(query) {
                    if matches!(
                        url.host_str(),
                        Some("vk.com" | "vkvideo.ru" | "vk.ru" | "m.vk.com")
                    ) && url.path() == "/video_ext.php"
                    {
                        let args: std::collections::HashMap<_, _> = url.query_pairs().collect();
                        if let (Some(owner), Some(id)) = (args.get("oid"), args.get("id")) {
                            return Ok(vec![video(
                                self.name,
                                &json!({"id":format!("{owner}_{id}"),"title":"Видео VK"}),
                                allow_restricted,
                                has_cookies,
                            )?]);
                        }
                    }
                }
            }
            let re = regex::Regex::new(match self.name {
                "Rutube" => r"rutube\.ru/(?:video|shorts|play/embed)/([a-fA-F0-9]{32})",
                "YouTube" => {
                    r"(?:youtu\.be/|youtube\.com/(?:watch\?.*?v=|shorts/|embed/))([\w-]{11})"
                }
                _ => r"(?:vkvideo\.ru|vk\.com|vk\.ru)/.*?video(-?\d+_\d+)",
            })?;
            let Some(m) = re.captures(query) else {
                return Ok(vec![]);
            };
            if self.name == "VK Видео" {
                let item = json!({"id":&m[1],"title":"Видео VK"});
                return Ok(vec![video(self.name, &item, allow_restricted, has_cookies)?]);
            }
            let mut item = self.metadata(&m[1]).await?;
            item["id"] = json!(&m[1]);
            return Ok(vec![video(self.name, &item, allow_restricted, has_cookies)?]);
        }
        let items = match self.name {
            "YouTube" => {
                let start = (page - 1) * count + 1;
                let end = page * count;
                let range = if page > 1 { Some((start, end)) } else { None };
                extract_range(
                    &format!("ytsearch{end}:{query}"),
                    true,
                    range,
                    self.cookies.as_ref(),
                    self.safe,
                )
                .await?["entries"]
                    .take()
            }
            "Rutube" => {
                // Rutube returns up to ~100 results on page=1 and 0 on page=2.
                // Fetch page=1 and slice cleanly across pages so infinite scroll shows all ~100 results!
                let mut data: Value = self
                    .client
                    .get("https://rutube.ru/api/search/video/")
                    .query(&[
                        ("query", query),
                        ("format", "json"),
                        ("adult", if self.safe { "false" } else { "true" }),
                        ("language", lang),
                        ("region", region),
                        ("page", "1"),
                    ])
                    .send()
                    .await?
                    .error_for_status()?
                    .json()
                    .await?;
                let all: Vec<Video> = data["results"]
                    .take()
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter_map(|v| video("Rutube", v, allow_restricted, has_cookies).ok())
                    .filter(|v| v.duration > 0.)
                    .collect();
                let skip = (page - 1) * count;
                return Ok(all.into_iter().skip(skip).take(count).collect());
            }
            "VK Видео" => return crate::vk::search(self.app, query, count, false, page).await,
            "Аниме" => {
                let cleaned = clean_anime_query(query);
                let mut seen_ids = std::collections::HashSet::new();
                let mut seen_names = std::collections::HashSet::new();
                let mut out = Vec::new();
                let norm = |s: &str| -> String {
                    s.chars()
                        .filter(|c| c.is_alphanumeric())
                        .flat_map(|c| c.to_lowercase())
                        .collect()
                };

                // Query BOTH YummyAnime (10,000+ titles, multi-dub + seasons) and AniLiberty in parallel!
                let (yani_res, al_res) = tokio::join!(
                    crate::anime::search_yani(self.client, &cleaned, count, page),
                    self.client
                        .get("https://aniliberty.top/api/v1/anime/catalog/releases")
                        .query(&[
                            ("f[search]", cleaned.as_str()),
                            ("limit", &count.to_string()),
                            ("page", &page.to_string()),
                        ])
                        .send()
                );

                if let Ok(yani_cards) = yani_res {
                    for card in yani_cards {
                        let nk = norm(&card.channel);
                        if seen_ids.insert(card.id.clone()) {
                            if !nk.is_empty() {
                                seen_names.insert(nk);
                            }
                            out.push(card);
                        }
                    }
                }

                if let Ok(r) = al_res {
                    if let Ok(v) = r.json::<Value>().await {
                        if let Some(arr) = v["data"].as_array().or_else(|| v.as_array()) {
                            for item in arr {
                                if let Some(card) = parse_anime_release_card(item) {
                                    let nk = norm(&card.channel);
                                    if seen_ids.insert(card.id.clone())
                                        && (nk.is_empty() || seen_names.insert(nk))
                                    {
                                        out.push(card);
                                    }
                                }
                            }
                        }
                    }
                }

                // Broaden search on page 1 if exact multi-word phrase returned very few hits
                if page == 1 && out.len() < 4 {
                    if let Some(kw) = cleaned
                        .split_whitespace()
                        .find(|w| w.chars().count() >= 4)
                        .filter(|&w| w != cleaned.as_str())
                    {
                        if let Ok(more) = crate::anime::search_yani(self.client, kw, count, 1).await
                        {
                            for card in more {
                                let nk = norm(&card.channel);
                                if seen_ids.insert(card.id.clone())
                                    && (nk.is_empty() || seen_names.insert(nk))
                                {
                                    out.push(card);
                                }
                            }
                        }
                    }
                }

                return Ok(out);
            }
            _ => bail!("Неизвестная платформа"),
        };
        Ok(items
            .as_array()
            .ok_or_else(|| anyhow!("Источник изменил формат ответа"))?
            .iter()
            .filter_map(|v| video(self.name, v, allow_restricted, has_cookies).ok())
            .filter(|v| v.duration > 0. || self.name == "VK Видео")
            .take(count)
            .collect())
    }
    async fn resolve_stream(&self, id: &str, p: &Proxy, codec: &str, lang: &str) -> Result<Value> {
        canonical(self.name, id)?;
        let has_cookies = self.cookies.is_some();
        let allow_restricted = !self.safe || has_cookies;
        if self.name == "Аниме" {
            if id.starts_with('y') {
                return crate::anime::yani_resolve(self.app, self.client, id, p).await;
            }
            let mut parts = id.split('_');
            let rid = parts.next().unwrap_or_default();
            let wanted_ord = parts.next().and_then(|s| s.parse::<f64>().ok()).unwrap_or(0.0);
            let (rel, seasons) = fetch_aniliberty_release(self.client, rid).await?;
            let title_main = rel["name"]["main"]
                .as_str()
                .or(rel["name"]["english"].as_str())
                .unwrap_or("Аниме")
                .to_owned();
            let poster = [&rel["poster"]["optimized"]["src"], &rel["poster"]["src"]]
                .into_iter()
                .find_map(Value::as_str)
                .map(aniliberty_img)
                .unwrap_or_default();
            let ch_url = format!("https://aniliberty.top/anime/releases/release/{rid}");
            let mut eps: Vec<&Value> = rel["episodes"]
                .as_array()
                .map(|a| a.iter().collect())
                .unwrap_or_default();
            eps.sort_by(|a, b| {
                let oa = a["ordinal"].as_f64().unwrap_or(0.0);
                let ob = b["ordinal"].as_f64().unwrap_or(0.0);
                oa.partial_cmp(&ob).unwrap_or(std::cmp::Ordering::Equal)
            });
            if eps.is_empty() {
                bail!("Серии для этого аниме пока недоступны")
            }
            let ep = if wanted_ord > 0.0 {
                eps.iter()
                    .copied()
                    .find(|e| (e["ordinal"].as_f64().unwrap_or(-1.0) - wanted_ord).abs() < 0.01)
                    .unwrap_or(eps[0])
            } else {
                eps[0]
            };
            let ep_ord = ep["ordinal"].as_f64().unwrap_or(1.0);
            let ep_ord_str = if ep_ord.fract() == 0.0 {
                format!("{}", ep_ord as i64)
            } else {
                format!("{ep_ord}")
            };
            let ep_name = ep["name"].as_str().unwrap_or_default();
            let full_title = if ep_name.is_empty() {
                format!("{title_main} — Серия {ep_ord_str}")
            } else {
                format!("{title_main} — Серия {ep_ord_str}: {ep_name}")
            };
            let referer = Some("https://aniliberty.top/".to_owned());
            let mut hls_levels = Vec::new();
            for (h, key_name) in [(1080u64, "hls_1080"), (720u64, "hls_720"), (480u64, "hls_480")] {
                if let Some(u) = ep[key_name].as_str().filter(|s| s.starts_with("http")) {
                    let clean = strip_ad_params(u);
                    hls_levels.push(json!({
                        "height": h,
                        "url": p.register_with_referer(&clean, referer.clone()),
                        "hls": true
                    }));
                }
            }
            let primary_hls = hls_levels
                .first()
                .and_then(|v| v["url"].as_str())
                .map(str::to_owned)
                .ok_or_else(|| anyhow!("Нет доступного видеопотока для этой серии"))?;
            let mut skip_segments = Vec::new();
            for (field, cat) in [("opening", "intro"), ("ending", "outro")] {
                if let (Some(s), Some(e)) = (
                    ep[field]["start"].as_f64(),
                    ep[field]["stop"].as_f64(),
                ) {
                    if e > s + 2.0 {
                        skip_segments.push(json!({"segment": [s, e], "category": cat}));
                    }
                }
            }
            let queue_videos: Vec<Video> = eps
                .iter()
                .map(|e| {
                    let ord = e["ordinal"].as_f64().unwrap_or(1.0);
                    let ord_s = if ord.fract() == 0.0 {
                        format!("{}", ord as i64)
                    } else {
                        format!("{ord}")
                    };
                    let en = e["name"].as_str().unwrap_or_default();
                    let et = if en.is_empty() {
                        format!("{title_main} — Серия {ord_s}")
                    } else {
                        format!("{title_main} — Серия {ord_s}: {en}")
                    };
                    let prev = [&e["preview"]["optimized"]["src"], &e["preview"]["src"]]
                        .into_iter()
                        .find_map(Value::as_str)
                        .map(aniliberty_img)
                        .filter(|s| !s.is_empty())
                        .unwrap_or_else(|| poster.clone());
                    Video {
                        platform: "Аниме".into(),
                        id: format!("{rid}_{ord_s}"),
                        url: ch_url.clone(),
                        title: et,
                        channel: title_main.clone(),
                        channel_id: rid.to_owned(),
                        channel_url: ch_url.clone(),
                        channel_avatar: poster.clone(),
                        thumbnail: prev,
                        duration: e["duration"].as_f64().unwrap_or(0.0),
                    }
                })
                .collect();
            p.prefetch(&primary_hls);
            return Ok(json!({
                "hls": primary_hls,
                "hls_levels": hls_levels,
                "skip_segments": skip_segments,
                "episodes": queue_videos,
                "seasons": seasons,
                "resolved_id": format!("{rid}_{ep_ord_str}"),
                "description": rel["description"],
                "title": full_title,
                "channel": title_main,
                "channel_id": rid,
                "channel_url": ch_url,
                "channel_avatar": poster,
                "thumbnail": poster,
                "duration": ep["duration"].as_f64().unwrap_or(0.0)
            }));
        }
        if self.name == "VK Видео" {
            // Try direct stream extraction via invisible WebView (and yt-dlp if cookies are attached)
            // so VK plays inside our unified native Linky player!
            if self.cookies.is_none() {
                return crate::vk::extract_stream(self.app, id, p).await;
            }
            if let Ok(direct) = crate::vk::extract_stream(self.app, id, p).await {
                return Ok(direct);
            }
        }
        if self.name == "Rutube" {
            let v = self.playback_info(id).await?;
            if !public(&v, allow_restricted, has_cookies) {
                bail!("Видео недоступно")
            }
            let stream = v["video_balancer"]["m3u8"]
                .as_str()
                .ok_or_else(|| anyhow!("Rutube не предоставил поток"))?;
            let captions = v["captions"]
                .as_array()
                .into_iter()
                .flatten()
                .filter(|c| c["lang"] == lang || c["language"] == lang)
                .find_map(|c| c["url"].as_str().or(c["file"].as_str()))
                .filter(|url| url.starts_with("https://"))
                .map(|url| p.register(url));
            let author_id = v["author"]["id"]
                .as_u64()
                .map(|n| n.to_string())
                .or_else(|| v["author"]["id"].as_str().map(str::to_owned))
                .unwrap_or_default();
            let author_url = v["author"]["site_url"]
                .as_str()
                .map(str::to_owned)
                .unwrap_or_else(|| {
                    if author_id.is_empty() {
                        String::new()
                    } else {
                        format!("https://rutube.ru/channel/{author_id}/")
                    }
                });
            let hls_url = p.register(stream);
            p.prefetch(&hls_url);
            return Ok(json!({
                "hls": hls_url,
                "description": v["description"],
                "subtitle": captions,
                "title": v["title"],
                "channel": v["author"]["name"],
                "channel_id": author_id,
                "channel_url": author_url,
                "channel_avatar": v["author"]["avatar_url"],
                "thumbnail": v["thumbnail_url"]
            }));
        }
        let v = self.playback_info(id).await?;
        if !public(&v, allow_restricted, has_cookies) {
            bail!("Видео недоступно")
        }
        let formats = v["formats"]
            .as_array()
            .ok_or_else(|| anyhow!("Нет доступных форматов"))?;
        let sound = formats
            .iter()
            .rev()
            .find(|f| f["vcodec"] == "none" && f["ext"] == "m4a" && f["protocol"] == "https")
            .and_then(|f| f["url"].as_str())
            .map(|s| p.register(s));
        let mut streams = std::collections::BTreeMap::new();
        let preferred = match codec {
            "VP9" => "vp",
            "AV1" => "av01",
            _ => "avc",
        };
        for f in formats {
            let Some(height) = f["height"].as_u64() else {
                continue;
            };
            let Some(url) = f["url"].as_str() else {
                continue;
            };
            let video = f["vcodec"].as_str().unwrap_or("");
            if f["protocol"] != "https" || video == "none" || height == 0 {
                continue;
            }
            let separate = f["acodec"] == "none";
            if separate && sound.is_none() {
                continue;
            }
            let score = if video.starts_with(preferred) {
                3
            } else if video.starts_with("avc") {
                2
            } else {
                1
            };
            let rank = (score, !separate);
            if streams.get(&height).is_some_and(|(r, _)| *r >= rank) {
                continue;
            }
            streams.insert(height,(rank,json!({"height":height,"url":p.register(url),"audio":if separate{sound.clone()}else{None}})));
        }
        fn pick_vtt(map: &Value, key: &str) -> Option<String> {
            map.get(key)?
                .as_array()?
                .iter()
                .find(|f| f["ext"] == "vtt")
                .and_then(|f| f["url"].as_str())
                .map(str::to_owned)
        }
        fn find_track(map: &Value, lang: &str) -> Option<(String, String)> {
            if let Some(u) = pick_vtt(map, lang) {
                return Some((lang.to_owned(), u));
            }
            let obj = map.as_object()?;
            let prefix = format!("{lang}-");
            for (k, _) in obj {
                if k == lang || k.starts_with(&prefix) {
                    if let Some(u) = pick_vtt(map, k) {
                        return Some((k.clone(), u));
                    }
                }
            }
            None
        }

        let mut subtitles_list = Vec::new();
        let mut primary_sub: Option<String> = None;

        if let Some((_, u)) = find_track(&v["subtitles"], lang) {
            let reg = p.register(&u);
            primary_sub = Some(reg.clone());
            subtitles_list.push(json!({"label": format!("Оригинал ({lang})"), "lang": lang, "url": reg}));
        } else if let Some((_, u)) = find_track(&v["automatic_captions"], lang) {
            let reg = p.register(&u);
            primary_sub = Some(reg.clone());
            subtitles_list.push(json!({"label": format!("Автосубтитры ({lang})"), "lang": lang, "url": reg}));
        }

        // Also offer English or auto-translated YouTube track (free via YouTube &tlang=...)
        for fallback_lang in ["en", "ja", "de", "es", "fr"] {
            if fallback_lang == lang {
                continue;
            }
            if let Some((_, u)) = find_track(&v["subtitles"], fallback_lang)
                .or_else(|| find_track(&v["automatic_captions"], fallback_lang))
            {
                if primary_sub.is_none() && u.contains("timedtext") {
                    let sep = if u.contains('?') { '&' } else { '?' };
                    let translated = format!("{u}{sep}tlang={lang}");
                    let reg_tr = p.register(&translated);
                    primary_sub = Some(reg_tr.clone());
                    subtitles_list.push(json!({
                        "label": format!("Автоперевод ({lang})"),
                        "lang": lang,
                        "url": reg_tr
                    }));
                }
                let reg_orig = p.register(&u);
                if primary_sub.is_none() {
                    primary_sub = Some(reg_orig.clone());
                }
                subtitles_list.push(json!({
                    "label": format!("Дорожка ({fallback_lang})"),
                    "lang": fallback_lang,
                    "url": reg_orig
                }));
                break;
            }
        }
        let subtitle = primary_sub;
        let streams: Vec<_> = streams.into_values().map(|(_, v)| v).collect();
        let hls = if streams.is_empty() {
            Some(
                p.register(
                    formats
                        .iter()
                        .rev()
                        .find(|f| f["protocol"].as_str().unwrap_or_default().contains("m3u8"))
                        .and_then(|f| f["url"].as_str())
                        .ok_or_else(|| anyhow!("Нет совместимого потока"))?,
                ),
            )
        } else {
            None
        };
        Ok(json!({
            "streams": streams,
            "hls": hls,
            "subtitle": subtitle,
            "subtitles_list": subtitles_list,
            "description": v["description"],
            "title": v["title"],
            "channel": v["channel"].as_str().or(v["uploader"].as_str()),
            "channel_id": v["channel_id"].as_str().or(v["uploader_id"].as_str()),
            "channel_url": v["channel_url"].as_str().or(v["uploader_url"].as_str()),
            "thumbnail": v["thumbnail"]
        }))
    }
}

impl Source<'_> {
    pub async fn channel(
        &self,
        channel_id: &str,
        channel_url: &str,
        channel_name: &str,
        video_id: &str,
        page: usize,
        tab: &str,
    ) -> Result<ChannelPage> {
        let page = page.max(1);
        let has_cookies = self.cookies.is_some();
        let allow_restricted = !self.safe || has_cookies;

        match self.name {
            "Rutube" => {
                let mut cid = channel_id.trim().to_owned();
                if cid.is_empty() && !video_id.is_empty() {
                    let meta = self.metadata(video_id).await?;
                    cid = meta["author"]["id"]
                        .as_u64()
                        .map(|n| n.to_string())
                        .or_else(|| meta["author"]["id"].as_str().map(str::to_owned))
                        .unwrap_or_default();
                }
                if cid.is_empty() || !cid.bytes().all(|b| b.is_ascii_digit()) {
                    bail!("Не удалось определить канал Rutube")
                }

                let ordering = if tab == "popular" {
                    "-hits"
                } else {
                    "-created_ts"
                };
                let profile_req = self
                    .client
                    .get(format!("https://rutube.ru/api/profile/user/{cid}/?format=json"))
                    .send();
                let videos_req = self
                    .client
                    .get(format!("https://rutube.ru/api/video/person/{cid}/"))
                    .query(&[
                        ("format", "json"),
                        ("page", &page.to_string()),
                        ("ordering", ordering),
                    ])
                    .send();
                let (profile_res, videos_res) = tokio::join!(profile_req, videos_req);

                let profile: Value = match profile_res {
                    Ok(r) if r.status().is_success() => r.json().await.unwrap_or(Value::Null),
                    _ => Value::Null,
                };
                let mut list: Value = videos_res?.error_for_status()?.json().await?;
                let has_more = list["has_next"].as_bool().unwrap_or(false);
                let name = profile["name"]
                    .as_str()
                    .filter(|s| !s.is_empty())
                    .unwrap_or(channel_name)
                    .to_owned();
                let avatar = profile["avatar_url"]
                    .as_str()
                    .filter(|u| u.starts_with("https://"))
                    .unwrap_or_default()
                    .to_owned();
                let url = format!("https://rutube.ru/channel/{cid}/");
                let videos: Vec<Video> = list["results"]
                    .take()
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter_map(|v| {
                        let mut item = video("Rutube", v, allow_restricted, has_cookies).ok()?;
                        if item.channel.is_empty() {
                            item.channel = name.clone();
                        }
                        if item.channel_id.is_empty() {
                            item.channel_id = cid.clone();
                        }
                        if item.channel_url.is_empty() {
                            item.channel_url = url.clone();
                        }
                        if item.channel_avatar.is_empty() {
                            item.channel_avatar = avatar.clone();
                        }
                        Some(item)
                    })
                    .collect();

                Ok(ChannelPage {
                    platform: "Rutube".into(),
                    id: cid,
                    name,
                    url,
                    avatar,
                    description: profile["description"]
                        .as_str()
                        .unwrap_or_default()
                        .to_owned(),
                    subscribers: profile["subscribers_count"].as_u64(),
                    total_videos: profile["video_count"].as_u64(),
                    videos,
                    has_more,
                    seasons: Vec::new(),
                    dubs: Vec::new(),
                    active_dub: String::new(),
                })
            }
            "YouTube" => {
                let mut cid = channel_id.trim().to_owned();
                let mut curl = channel_url.trim().to_owned();
                if cid.is_empty() && curl.is_empty() && !video_id.is_empty() {
                    let meta = self.metadata(video_id).await?;
                    cid = meta["channel_id"]
                        .as_str()
                        .or(meta["uploader_id"].as_str())
                        .unwrap_or_default()
                        .to_owned();
                    curl = meta["channel_url"]
                        .as_str()
                        .or(meta["uploader_url"].as_str())
                        .unwrap_or_default()
                        .to_owned();
                }

                let base_url = if cid.starts_with("UC")
                    && cid
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b))
                {
                    format!("https://www.youtube.com/channel/{cid}")
                } else if curl.starts_with("https://www.youtube.com/")
                    || curl.starts_with("https://youtube.com/")
                {
                    curl.trim_end_matches('/')
                        .trim_end_matches("/videos")
                        .trim_end_matches("/streams")
                        .trim_end_matches("/shorts")
                        .trim_end_matches("/featured")
                        .to_owned()
                } else if cid.starts_with('@')
                    && cid
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b"@._-".contains(&b))
                {
                    format!("https://www.youtube.com/{cid}")
                } else {
                    bail!("Не удалось определить адрес канала YouTube")
                };

                let suffix = match tab {
                    "streams" => "streams",
                    "shorts" => "shorts",
                    _ => "videos",
                };
                let target = format!("{base_url}/{suffix}");
                let page_size = 24usize;
                let start = (page - 1) * page_size + 1;
                let end = page * page_size;
                let mut data = extract_range(
                    &target,
                    true,
                    Some((start, end)),
                    self.cookies.as_ref(),
                    self.safe,
                )
                .await?;

                let resolved_id = data["channel_id"]
                    .as_str()
                    .filter(|s| !s.is_empty())
                    .map(str::to_owned)
                    .unwrap_or(cid);
                let resolved_name = data["channel"]
                    .as_str()
                    .or(data["uploader"].as_str())
                    .or_else(|| {
                        data["title"].as_str().map(|t| {
                            t.trim_end_matches(" - Videos")
                                .trim_end_matches(" - Live")
                                .trim_end_matches(" - Shorts")
                        })
                    })
                    .filter(|s| !s.is_empty())
                    .unwrap_or(channel_name)
                    .to_owned();
                let avatar = data["thumbnails"]
                    .as_array()
                    .and_then(|arr| {
                        arr.iter()
                            .find(|t| t["id"] == "avatar_uncropped")
                            .or_else(|| {
                                arr.iter().rev().find(|t| {
                                    let w = t["width"].as_u64().unwrap_or(0);
                                    let h = t["height"].as_u64().unwrap_or(0);
                                    w > 0 && w == h
                                })
                            })
                            .and_then(|t| t["url"].as_str())
                    })
                    .filter(|u| u.starts_with("https://"))
                    .unwrap_or_default()
                    .to_owned();
                let raw_entries = data["entries"].take();
                let raw_len = raw_entries.as_array().map(|a| a.len()).unwrap_or(0);
                let videos: Vec<Video> = raw_entries
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter_map(|v| {
                        let mut item = video("YouTube", v, allow_restricted, has_cookies).ok()?;
                        if item.channel.is_empty() {
                            item.channel = resolved_name.clone();
                        }
                        if item.channel_id.is_empty() {
                            item.channel_id = resolved_id.clone();
                        }
                        if item.channel_url.is_empty() {
                            item.channel_url = base_url.clone();
                        }
                        if item.channel_avatar.is_empty() {
                            item.channel_avatar = avatar.clone();
                        }
                        Some(item)
                    })
                    .collect();

                Ok(ChannelPage {
                    platform: "YouTube".into(),
                    id: resolved_id,
                    name: resolved_name,
                    url: base_url,
                    avatar,
                    description: data["description"]
                        .as_str()
                        .unwrap_or_default()
                        .to_owned(),
                    subscribers: data["channel_follower_count"].as_u64(),
                    total_videos: None,
                    videos,
                    has_more: raw_len >= page_size,
                    seasons: Vec::new(),
                    dubs: Vec::new(),
                    active_dub: String::new(),
                })
            }
            "VK Видео" => {
                let cid = if !channel_id.trim().is_empty() {
                    channel_id.trim().to_owned()
                } else {
                    video_id.split('_').next().unwrap_or_default().to_owned()
                };
                crate::vk::channel(self.app, &cid, channel_url, channel_name, page).await
            }
            "Аниме" => {
                let rid = if !channel_id.trim().is_empty() {
                    channel_id.trim().to_owned()
                } else {
                    video_id.split('_').next().unwrap_or_default().to_owned()
                };
                if rid.starts_with('y') {
                    let dub = if tab == "videos" { "" } else { tab };
                    return crate::anime::yani_channel(self.client, &rid, channel_name, dub).await;
                }
                if rid.is_empty() || !rid.bytes().all(|b| b.is_ascii_digit()) {
                    bail!("Не удалось определить аниме-релиз")
                }
                let (rel, seasons) = fetch_aniliberty_release(self.client, &rid).await?;
                let title_main = rel["name"]["main"]
                    .as_str()
                    .or(rel["name"]["english"].as_str())
                    .unwrap_or(channel_name)
                    .to_owned();
                let poster = [&rel["poster"]["optimized"]["src"], &rel["poster"]["src"]]
                    .into_iter()
                    .find_map(Value::as_str)
                    .map(aniliberty_img)
                    .unwrap_or_default();
                let ch_url = format!("https://aniliberty.top/anime/releases/release/{rid}");
                let mut eps: Vec<&Value> = rel["episodes"]
                    .as_array()
                    .map(|a| a.iter().collect())
                    .unwrap_or_default();
                eps.sort_by(|a, b| {
                    let oa = a["ordinal"].as_f64().unwrap_or(0.0);
                    let ob = b["ordinal"].as_f64().unwrap_or(0.0);
                    oa.partial_cmp(&ob).unwrap_or(std::cmp::Ordering::Equal)
                });
                let total = eps.len() as u64;
                let videos: Vec<Video> = eps
                    .into_iter()
                    .map(|e| {
                        let ord = e["ordinal"].as_f64().unwrap_or(1.0);
                        let ord_s = if ord.fract() == 0.0 {
                            format!("{}", ord as i64)
                        } else {
                            format!("{ord}")
                        };
                        let en = e["name"].as_str().unwrap_or_default();
                        let et = if en.is_empty() {
                            format!("{title_main} — Серия {ord_s}")
                        } else {
                            format!("{title_main} — Серия {ord_s}: {en}")
                        };
                        let prev = [&e["preview"]["optimized"]["src"], &e["preview"]["src"]]
                            .into_iter()
                            .find_map(Value::as_str)
                            .map(aniliberty_img)
                            .filter(|s| !s.is_empty())
                            .unwrap_or_else(|| poster.clone());
                        Video {
                            platform: "Аниме".into(),
                            id: format!("{rid}_{ord_s}"),
                            url: ch_url.clone(),
                            title: et,
                            channel: title_main.clone(),
                            channel_id: rid.clone(),
                            channel_url: ch_url.clone(),
                            channel_avatar: poster.clone(),
                            thumbnail: prev,
                            duration: e["duration"].as_f64().unwrap_or(0.0),
                        }
                    })
                    .collect();
                Ok(ChannelPage {
                    platform: "Аниме".into(),
                    id: rid,
                    name: title_main,
                    url: ch_url,
                    avatar: poster,
                    description: rel["description"]
                        .as_str()
                        .unwrap_or_default()
                        .to_owned(),
                    subscribers: rel["added_in_users_favorites"].as_u64(),
                    total_videos: Some(total),
                    videos,
                    has_more: false,
                    seasons,
                    dubs: vec!["AniLibria".into()],
                    active_dub: "AniLibria".into(),
                })
            }
            _ => bail!("Неизвестная платформа"),
        }
    }
}
