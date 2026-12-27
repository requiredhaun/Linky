use crate::proxy::Proxy;
use anyhow::{anyhow, bail, Result};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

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
        "Аниме" => {
            regex::Regex::new(r"^(?:y\d+(?:_\d+)?|\d+(?:_\d+(?:\.\d+)?)?)$")?.is_match(id)
        }
        _ => false,
    };
    if !valid {
        bail!("Проверьте ссылку на видео")
    }
    Ok(match platform {
        "Аниме" => {
            let rid = id.split('_').next().unwrap_or(id);
            if let Some(ya) = rid.strip_prefix('y') {
                format!("https://site.yummyani.me/catalog/item/{ya}")
            } else {
                format!("https://aniliberty.top/anime/releases/release/{rid}")
            }
        }
        _ => bail!("Неизвестный источник"),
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
        &r["poster"]["optimized"]["preview"],
        &r["poster"]["preview"],
        &r["poster"]["optimized"]["src"],
        &r["poster"]["src"],
    ]
    .into_iter()
    .filter_map(Value::as_str)
    .find(|url| !url.is_empty())
    .map(aniliberty_img)
    .unwrap_or_default();
    let dur = r["average_duration_of_episode"].as_f64().unwrap_or(24.0) * 60.0;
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
pub struct Source<'a> {
    pub app: &'a tauri::AppHandle,
    pub name: &'a str,
    pub client: &'a Client,
}
async fn fetch_aniliberty_release(client: &Client, rid: &str) -> Result<(Arc<Value>, Vec<SeasonInfo>)> {
    static AL_CACHE: Mutex<Vec<(String, Instant, Arc<Value>, Vec<SeasonInfo>)>> = Mutex::new(Vec::new());
    {
        let mut cache = AL_CACHE.lock().unwrap();
        cache.retain(|(_, at, _, _)| at.elapsed() < Duration::from_secs(180));
        if let Some((_, _, rel, seasons)) = cache.iter().find(|(k, _, _, _)| k == rid) {
            return Ok((rel.clone(), seasons.clone()));
        }
    }
    // Read the release body immediately and only wait briefly for optional seasons.
    let release = async {
        client.get(format!("https://aniliberty.top/api/v1/anime/releases/{rid}"))
            .send().await?.error_for_status()?.json::<Value>().await
    };
    let franchise = fetch_anime_seasons(client, rid);
    tokio::pin!(release, franchise);
    let (result, seasons) = tokio::select! {
        result = &mut release => {
            let seasons = tokio::time::timeout(Duration::from_millis(350), franchise)
                .await.unwrap_or_default();
            (result, seasons)
        }
        seasons = &mut franchise => (release.await, seasons)
    };
    let rel = Arc::new(result?);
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
    pub async fn search(
        &self,
        query: &str,
        count: usize,
        _lang: &str,
        _region: &str,
        page: usize,
    ) -> Result<Vec<Video>> {
        let page = page.max(1);
        if self.name != "Аниме" {
            bail!("Источник больше не поддерживается")
        }
        let query = query.trim();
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

        // Give a slower catalogue a short grace period only after useful hits.
        // An empty response or error never masks results from the other source.
        let primary = crate::anime::search_yani(self.client, &cleaned, count, page);
        let secondary = async {
            self.client
                .get("https://aniliberty.top/api/v1/anime/catalog/releases")
                .query(&[
                    ("f[search]", cleaned.as_str()),
                    ("limit", &count.to_string()),
                    ("page", &page.to_string()),
                ])
                .send()
                .await?
                .error_for_status()?
                .json::<Value>()
                .await
        };
        tokio::pin!(primary, secondary);
        let grace = Duration::from_millis(650);
        let (yani_res, al_res) = tokio::select! {
            first = &mut primary => {
                let other = if first.as_ref().is_ok_and(|items| !items.is_empty()) {
                    tokio::time::timeout(grace, secondary).await.unwrap_or(Ok(Value::Null))
                } else { secondary.await };
                (first, other)
            },
            first = &mut secondary => {
                let useful = first.as_ref().ok().and_then(|v| v["data"].as_array().or_else(||v.as_array()))
                    .is_some_and(|arr| arr.iter().any(|r| parse_anime_release_card(r).is_some()));
                let other = if useful {
                    tokio::time::timeout(grace,primary).await.unwrap_or(Ok(Vec::new()))
                } else {primary.await};
                (other,first)
            }
        };
        if yani_res.is_err() && al_res.is_err() {
            bail!("Оба каталога недоступны. Проверьте подключение и повторите поиск.")
        }
        if let Ok(v) = al_res {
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
        if let Ok(cards) = yani_res {
            for card in cards {
                let nk = norm(&card.channel);
                if seen_ids.insert(card.id.clone()) && (nk.is_empty() || seen_names.insert(nk)) {
                    out.push(card);
                }
            }
        }

        // Broaden search on page 1 if exact multi-word phrase returned very few hits
        if page == 1 && out.is_empty() {
            if let Some(kw) = cleaned
                .split_whitespace()
                .find(|w| w.chars().count() >= 4)
                .filter(|&w| w != cleaned.as_str())
            {
                if let Ok(more) = crate::anime::search_yani(self.client, kw, count, 1).await {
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
    pub async fn resolve_stream(
        &self,
        id: &str,
        p: &Proxy,
        _codec: &str,
        _lang: &str,
    ) -> Result<Value> {
        canonical(self.name, id)?;
        if id.starts_with('y') {
            return crate::anime::yani_resolve(self.app, self.client, id, p).await;
        }
        let mut parts = id.split('_');
        let rid = parts.next().unwrap_or_default();
        let wanted_ord = parts
            .next()
            .and_then(|s| s.parse::<f64>().ok())
            .unwrap_or(0.0);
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
        for (h, key_name) in [
            (1080u64, "hls_1080"),
            (720u64, "hls_720"),
            (480u64, "hls_480"),
        ] {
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
            if let (Some(s), Some(e)) = (ep[field]["start"].as_f64(), ep[field]["stop"].as_f64()) {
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

    pub async fn channel(
        &self,
        channel_id: &str,
        _channel_url: &str,
        channel_name: &str,
        video_id: &str,
        _page: usize,
        tab: &str,
    ) -> Result<ChannelPage> {
        match self.name {
            "Аниме" => {
                let rid = if !channel_id.trim().is_empty() {
                    channel_id.trim().to_owned()
                } else {
                    video_id.split('_').next().unwrap_or_default().to_owned()
                };
                canonical("Аниме", &rid)?;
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
                    description: rel["description"].as_str().unwrap_or_default().to_owned(),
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

#[test]
fn catalog_prefers_preview_and_preserves_episode_selector() {
    let release = json!({
        "id": 123, "name": {"main":"Title"},
        "poster": {"optimized":{"preview":"https://example.org/small.jpg", "src":"https://example.org/large.jpg"}}
    });
    let card = parse_anime_release_card(&release).unwrap();
    assert_eq!(card.thumbnail, "https://example.org/small.jpg");
    assert_eq!(card.id, "123_0");
    assert_eq!(card.channel_id, "123");
}
