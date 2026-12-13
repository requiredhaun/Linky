use axum::{
    body::Body,
    extract::{Path, State},
    http::{header, HeaderMap, StatusCode},
    response::{IntoResponse, Response},
    routing::get,
    Router,
};
use reqwest::{Client, Url};
use std::{
    collections::{HashMap, VecDeque},
    sync::{Arc, LazyLock, Mutex},
    time::{Duration, Instant},
};
use uuid::Uuid;

#[derive(Clone)]
struct Entry {
    url: String,
    backup: Option<String>,
    referer: Option<String>,
}

struct Playlist {
    source: String,
    referer: Option<String>,
    base: Url,
    body: Arc<str>,
    fetched: Instant,
}

#[derive(Clone)]
pub struct Proxy {
    client: Client,
    base: String,
    urls: Arc<Mutex<HashMap<String, Entry>>>,
    playlists: Arc<Mutex<VecDeque<Playlist>>>,
}

fn is_ad_line(line: &str) -> bool {
    let lower = line.to_ascii_lowercase();
    lower.contains("adfox")
        || lower.contains("yastatic.net/awaps")
        || lower.contains("doubleclick.net")
        || lower.contains("googlesyndication")
        || lower.contains("/ads/")
        || lower.contains("/ad/")
        || lower.contains("preroll")
        || lower.contains("midroll")
        || lower.contains("vast")
        || lower.contains("video_ad")
        || lower.contains("anilibria_ad")
}

impl Proxy {
    pub async fn start() -> anyhow::Result<Self> {
        let socket = tokio::net::TcpListener::bind("127.0.0.1:0").await?;
        let proxy = Self {
            client: Client::builder()
                .tcp_keepalive(Duration::from_secs(30))
                .tcp_nodelay(true)
                .pool_idle_timeout(Duration::from_secs(60))
                .pool_max_idle_per_host(12)
                .connect_timeout(Duration::from_secs(5))
                .read_timeout(Duration::from_secs(20))
                .user_agent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
                .build()?,
            base: format!("http://{}", socket.local_addr()?),
            urls: Default::default(),
            playlists: Default::default(),
        };
        let router = Router::new()
            .route("/{key}", get(fetch))
            .with_state(proxy.clone());
        tokio::spawn(async move {
            let _ = axum::serve(socket, router).await;
        });
        Ok(proxy)
    }

    pub fn reset(&self) {
        self.urls.lock().unwrap().clear()
    }

    pub fn register(&self, url: &str) -> String {
        self.register_with_referer(url, None)
    }

    pub fn register_with_referer(&self, url: &str, referer: Option<String>) -> String {
        self.add(url, referer, None)
    }

    fn add(&self, url: &str, referer: Option<String>, backup: Option<String>) -> String {
        let key = Uuid::new_v4().simple().to_string();
        self.urls.lock().unwrap().insert(
            key.clone(),
            Entry {
                url: url.to_owned(),
                backup,
                referer,
            },
        );
        format!("{}/{}", self.base, key)
    }

    /// Fire-and-forget warm-up of an HLS playlist registered on this proxy.
    /// While `resolve` serializes back to the WebView and hls.js boots up,
    /// the manifest is already fetched and cached in RAM.
    pub fn prefetch(&self, proxy_url: &str) {
        let Some(key) = proxy_url.rsplit('/').next().map(str::to_owned) else {
            return;
        };
        let proxy = self.clone();
        tokio::spawn(async move {
            let entry = { proxy.urls.lock().unwrap().get(&key).cloned() };
            let Some(entry) = entry else {
                return;
            };
            if proxy.cached(&entry.url, &entry.referer).is_some() {
                return;
            }
            let mut req = proxy.client.get(&entry.url);
            if let Some(ref referer) = entry.referer {
                req = req.header(header::REFERER, referer);
            }
            let Ok(Ok(resp)) = tokio::time::timeout(Duration::from_secs(6), req.send()).await else {
                return;
            };
            if !resp.status().is_success() {
                return;
            }
            let mime = resp
                .headers()
                .get(header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok())
                .unwrap_or_default()
                .to_ascii_lowercase();
            let base = resp.url().clone();
            if mime.contains("mpegurl") || base.path().ends_with(".m3u8") {
                if let Ok(text) = resp.text().await {
                    proxy.remember(&entry.url, &entry.referer, &base, &text);
                }
            }
        });
    }

    // Cache the original text, then issue fresh localhost keys on each load.
    // Never serve stale live media playlists or persist signed URLs on disk.
    fn remember(&self, source: &str, referer: &Option<String>, base: &Url, body: &str) {
        if body.len() > 2_000_000
            || !(body.contains("#EXT-X-ENDLIST") || body.contains("#EXT-X-STREAM-INF"))
        {
            return;
        }
        let mut cache = self.playlists.lock().unwrap();
        cache.retain(|p| !(p.source == source && &p.referer == referer));
        while cache.len() >= 16 {
            cache.pop_front();
        }
        cache.push_back(Playlist {
            source: source.into(),
            referer: referer.clone(),
            base: base.clone(),
            body: body.into(),
            fetched: Instant::now(),
        });
    }

    fn cached(&self, source: &str, referer: &Option<String>) -> Option<(Url, Arc<str>)> {
        let mut cache = self.playlists.lock().unwrap();
        cache.retain(|p| p.fetched.elapsed() < Duration::from_secs(120));
        cache
            .iter()
            .find(|p| p.source == source && &p.referer == referer)
            .map(|p| (p.base.clone(), p.body.clone()))
    }

    fn playlist(&self, base: &Url, body: &str, referer: &Option<String>) -> String {
        static URI: LazyLock<regex::Regex> =
            LazyLock::new(|| regex::Regex::new(r#"URI="([^"]+)""#).unwrap());
        let link = |s: &str| {
            base.join(s)
                .ok()
                .filter(|u| matches!(u.scheme(), "http" | "https"))
                .map(|u| self.register_with_referer(u.as_str(), referer.clone()))
                .unwrap_or_default()
        };
        let mut output = String::with_capacity(body.len());
        let lines: Vec<&str> = body.lines().collect();

        // Strip injected ad segments and SCTE35/cue-out blocks from media playlists.
        let mut in_ad_block = false;
        let mut skip_next_uri = false;
        let mut i = 0;
        while i < lines.len() {
            let line = lines[i];
            // Expose one level per bitrate. A duplicate CDN entry can make
            // hls.js switch mirrors mid-playback even on a healthy connection.
            if !in_ad_block
                && line.starts_with("#EXT-X-STREAM-INF")
                && lines.get(i + 2) == Some(&line)
            {
                if let Some((direct, cdn)) = rutube_pair(&lines[i..]) {
                    output.push_str(line);
                    output.push('\n');
                    output.push_str(&self.add(direct, referer.clone(), Some(cdn.into())));
                    output.push('\n');
                    i += 4;
                    continue;
                }
            }
            if line.starts_with("#EXT-X-CUE-OUT")
                || (line.starts_with("#EXT-X-DATERANGE") && line.contains("SCTE35-OUT"))
            {
                in_ad_block = true;
                i += 1;
                continue;
            }
            if line.starts_with("#EXT-X-CUE-IN")
                || (line.starts_with("#EXT-X-DATERANGE") && line.contains("SCTE35-IN"))
            {
                in_ad_block = false;
                i += 1;
                continue;
            }
            if in_ad_block {
                i += 1;
                continue;
            }
            if line.starts_with("#EXTINF") {
                if let Some(next_line) = lines.get(i + 1) {
                    if !next_line.starts_with('#') && is_ad_line(next_line) {
                        skip_next_uri = true;
                        i += 1;
                        continue;
                    }
                }
            }
            if skip_next_uri {
                skip_next_uri = false;
                i += 1;
                continue;
            }
            if line.starts_with('#') && !line.contains("URI=") {
                output.push_str(line);
            } else if line.starts_with('#') {
                output.push_str(&URI.replace_all(line, |m: &regex::Captures| {
                    format!("URI=\"{}\"", link(&m[1]))
                }));
            } else if !line.is_empty() {
                if is_ad_line(line) {
                    i += 1;
                    continue;
                }
                output.push_str(&link(line));
            }
            output.push('\n');
            i += 1;
        }
        output
    }
}

fn rutube_pair<'a>(lines: &[&'a str]) -> Option<(&'a str, &'a str)> {
    let a = *lines.get(1)?;
    let b = *lines.get(3)?;
    let first = Url::parse(a).ok()?;
    let second = Url::parse(b).ok()?;
    if first.scheme() != "https" || second.scheme() != "https" {
        return None;
    }
    let (ha, hb) = (first.host_str()?, second.host_str()?);
    if ha.ends_with(".rutube.ru") && hb.ends_with(".rtbcdn.ru") {
        Some((a, b))
    } else if hb.ends_with(".rutube.ru") && ha.ends_with(".rtbcdn.ru") {
        Some((b, a))
    } else {
        None
    }
}

async fn fetch(State(p): State<Proxy>, Path(key): Path<String>, headers: HeaderMap) -> Response {
    let mut res = match relay(&p, key, headers).await {
        Ok(r) => r,
        Err(_) => StatusCode::BAD_GATEWAY.into_response(),
    };
    res.headers_mut()
        .insert(header::ACCESS_CONTROL_ALLOW_ORIGIN, "*".parse().unwrap());
    res.headers_mut().insert(
        header::ACCESS_CONTROL_EXPOSE_HEADERS,
        "Content-Range, Accept-Ranges, Content-Length"
            .parse()
            .unwrap(),
    );
    res
}

async fn relay(p: &Proxy, key: String, headers: HeaderMap) -> anyhow::Result<Response> {
    let entry = p
        .urls
        .lock()
        .unwrap()
        .get(&key)
        .cloned()
        .ok_or_else(|| anyhow::anyhow!("Поток закрыт"))?;
    let reusable = !headers.contains_key(header::RANGE);
    if reusable {
        if let Some((base, text)) = p.cached(&entry.url, &entry.referer) {
            return Ok(Response::builder()
                .header(header::CONTENT_TYPE, "application/vnd.apple.mpegurl")
                .body(Body::from(p.playlist(&base, &text, &entry.referer)))?);
        }
    }
    let build_req = |url: &str| {
        let mut request = p.client.get(url);
        if let Some(ref referer) = entry.referer {
            request = request.header(header::REFERER, referer);
        }
        if let Some(range) = headers.get(header::RANGE) {
            request = request.header(header::RANGE, range);
        }
        request
    };
    let upstream = if let Some(backup) = &entry.backup {
        match tokio::time::timeout(Duration::from_secs(4), build_req(&entry.url).send()).await {
            Ok(Ok(response)) if response.status().is_success() => response,
            _ => build_req(backup).send().await?,
        }
    } else {
        match build_req(&entry.url).send().await {
            Ok(resp) => resp,
            Err(_) => build_req(&entry.url).send().await?,
        }
    };
    let mut res = Response::builder().status(upstream.status());
    let mime = upstream
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or_default();
    if mime.to_lowercase().contains("mpegurl") || upstream.url().path().ends_with(".m3u8") {
        let base = upstream.url().clone();
        let ok = upstream.status().is_success();
        let text = upstream.text().await?;
        if reusable && ok {
            p.remember(&entry.url, &entry.referer, &base, &text);
        }
        return Ok(res
            .header(header::CONTENT_TYPE, "application/vnd.apple.mpegurl")
            .body(Body::from(p.playlist(&base, &text, &entry.referer)))?);
    }
    for h in [
        header::CONTENT_TYPE,
        header::CONTENT_LENGTH,
        header::CONTENT_RANGE,
        header::ACCEPT_RANGES,
    ] {
        if let Some(value) = upstream.headers().get(&h) {
            res = res.header(h, value);
        }
    }
    Ok(res.body(Body::from_stream(upstream.bytes_stream()))?)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn cached_vod_survives_key_reset_but_live_is_never_cached() {
        let proxy = Proxy::start().await.unwrap();
        let base = Url::parse("https://river-1.rutube.ru/video.m3u8").unwrap();
        let live = "#EXTM3U\n#EXTINF:4,\nchunk.ts\n";
        proxy.remember(base.as_str(), &None, &base, live);
        assert!(proxy.cached(base.as_str(), &None).is_none());
        let vod = format!("{live}#EXT-X-ENDLIST\n");
        proxy.remember(base.as_str(), &None, &base, &vod);
        let old = proxy.playlist(&base, &vod, &None);
        proxy.reset();
        let (url, body) = proxy.cached(base.as_str(), &None).unwrap();
        assert_ne!(old, proxy.playlist(&url, &body, &None));
    }

    #[tokio::test]
    async fn alternate_hosts_share_a_level_but_keep_their_own_urls() {
        let proxy = Proxy::start().await.unwrap();
        let base = Url::parse("https://rutube.ru/master.m3u8").unwrap();
        let tag = "#EXT-X-STREAM-INF:BANDWIDTH=200000";
        let a = "https://a.rtbcdn.ru/video.m3u8?sign=1";
        let b = "https://b.rutube.ru/video.m3u8?sign=2";
        for (first, second) in [(a, b), (b, a)] {
            let input = format!("#EXTM3U\n{tag}\n{first}\n{tag}\n{second}\n");
            let body = proxy.playlist(&base, &input, &None);
            assert_eq!(body.matches(tag).count(), 1);
            let id = body.lines().last().unwrap().rsplit('/').next().unwrap();
            let entry = &proxy.urls.lock().unwrap()[id];
            assert_eq!(entry.url, b);
            assert_eq!(entry.backup.as_deref(), Some(a));
        }
    }

    #[tokio::test]
    async fn unrelated_levels_and_relative_segments_are_preserved() {
        let proxy = Proxy::start().await.unwrap();
        let base = Url::parse("https://example.org/hls/index.m3u8").unwrap();
        let tag = "#EXT-X-STREAM-INF:BANDWIDTH=300000";
        let body = proxy.playlist(&base, &format!("{tag}\na.m3u8\n{tag}\nb.m3u8\n"), &None);
        assert_eq!(body.matches(tag).count(), 2);
        let body = proxy.playlist(&base, "#EXTM3U\n#EXTINF:4,\nchunk.ts\n", &None);
        let id = body.lines().last().unwrap().rsplit('/').next().unwrap();
        assert_eq!(
            proxy.urls.lock().unwrap()[id].url,
            "https://example.org/hls/chunk.ts"
        );
    }
}
