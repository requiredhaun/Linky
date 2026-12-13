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
    collections::HashMap,
    sync::{Arc, Mutex},
    time::Duration,
};
use uuid::Uuid;

#[derive(Clone)]
struct Entry {
    url: String,
    referer: Option<String>,
}

#[derive(Clone)]
pub struct Proxy {
    client: Client,
    base: String,
    urls: Arc<Mutex<HashMap<String, Entry>>>,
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
                .connect_timeout(Duration::from_secs(10))
                .read_timeout(Duration::from_secs(25))
                .user_agent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
                .build()?,
            base: format!("http://{}", socket.local_addr()?),
            urls: Default::default(),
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
        let key = Uuid::new_v4().simple().to_string();
        self.urls.lock().unwrap().insert(
            key.clone(),
            Entry {
                url: url.to_owned(),
                referer,
            },
        );
        format!("{}/{}", self.base, key)
    }

    fn playlist(&self, base: &Url, body: &str, referer: &Option<String>) -> String {
        let uri = regex::Regex::new(r#"URI="([^"]+)""#).unwrap();
        let link = |s: &str| {
            base.join(s)
                .ok()
                .filter(|u| matches!(u.scheme(), "http" | "https"))
                .map(|u| self.register_with_referer(u.as_str(), referer.clone()))
                .unwrap_or_default()
        };
        let mut output = String::new();
        let mut lines: Vec<&str> = body.lines().collect();

        // Put Rutube's direct mirror before its CDN for each matching bitrate.
        if body.contains("#EXT-X-STREAM-INF") {
            for i in 3..lines.len() {
                if lines[i - 1].starts_with("#EXT-X-STREAM-INF")
                    && lines[i - 1] == lines[i - 3]
                    && lines[i].contains(".rutube.ru/")
                {
                    lines.swap(i, i - 2);
                }
            }
        }

        // Strip injected ad segments and SCTE35/cue-out blocks from media playlists.
        let mut in_ad_block = false;
        let mut skip_next_uri = false;
        let mut i = 0;
        while i < lines.len() {
            let line = lines[i];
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
            if line.starts_with('#') {
                output.push_str(&uri.replace_all(line, |m: &regex::Captures| {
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
    let mut request = p.client.get(&entry.url);
    if let Some(ref referer) = entry.referer {
        request = request.header(header::REFERER, referer);
    }
    if let Some(range) = headers.get(header::RANGE) {
        request = request.header(header::RANGE, range);
    }
    let upstream = request.send().await?;
    let mut res = Response::builder().status(upstream.status());
    let mime = upstream
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or_default();
    if mime.to_lowercase().contains("mpegurl") || upstream.url().path().ends_with(".m3u8") {
        let base = upstream.url().clone();
        let text = upstream.text().await?;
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
