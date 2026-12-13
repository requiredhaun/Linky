use anyhow::{anyhow, ensure, Context, Result};
use reqwest::{header, Client, StatusCode};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    path::{Path, PathBuf},
    time::{Duration, Instant},
};
use tauri::{ipc::Channel, AppHandle, Manager};
use tokio::{
    fs,
    io::{AsyncReadExt, AsyncWriteExt},
    sync::{Mutex, Notify},
};

const REPO: &str = "requiredhaun/Linky";
const SETUP: &str = "Linky-Setup.exe";
static UPDATE: Mutex<Option<Asset>> = Mutex::const_new(None);
static PAUSE: Notify = Notify::const_new();

#[derive(Deserialize)]
struct Release {
    tag_name: String,
    assets: Vec<Asset>,
}

#[derive(Deserialize)]
struct Asset {
    name: String,
    browser_download_url: String,
    size: u64,
    digest: Option<String>,
}

#[derive(Serialize, Clone)]
pub struct Progress {
    bytes: u64,
    total: u64,
    retry: u32,
}

fn version(raw: &str) -> Result<[u64; 3]> {
    let parts = raw
        .split('.')
        .map(str::parse)
        .collect::<Result<Vec<_>, _>>()?;
    parts
        .try_into()
        .map_err(|_| anyhow!("Неверная версия Linky"))
}

impl Asset {
    fn hash(&self) -> Result<&str> {
        self.digest
            .as_deref()
            .and_then(|d| d.strip_prefix("sha256:"))
            .filter(|s| s.len() == 64 && s.bytes().all(|c| c.is_ascii_hexdigit()))
            .context("GitHub не предоставил SHA-256 установщика")
    }

    fn path(&self, app: &AppHandle) -> Result<PathBuf> {
        Ok(app
            .path()
            .app_cache_dir()?
            .join("updates")
            .join(format!("Linky-{}.exe", self.hash()?)))
    }

    async fn verified(&self, path: &Path) -> Result<bool> {
        if !fs::try_exists(path).await? {
            return Ok(false);
        }
        let mut file = fs::File::open(path).await?;
        if file.metadata().await?.len() != self.size {
            return Ok(false);
        }
        let mut sha = Sha256::new();
        let mut buf = vec![0; 128 * 1024];
        loop {
            let n = file.read(&mut buf).await?;
            if n == 0 {
                break;
            }
            sha.update(&buf[..n]);
        }
        Ok(format!("{:x}", sha.finalize()) == self.hash()?)
    }

    async fn transfer(
        &self,
        client: &Client,
        part: &Path,
        progress: &impl Fn(Progress),
    ) -> Result<()> {
        let mut bytes = if fs::try_exists(part).await? {
            fs::metadata(part).await?.len()
        } else {
            0
        };
        if bytes == self.size {
            return Ok(());
        }
        if bytes > self.size {
            bytes = 0;
        }
        let mut request = client
            .get(&self.browser_download_url)
            .header(header::ACCEPT_ENCODING, "identity");
        if bytes > 0 {
            request = request.header(header::RANGE, format!("bytes={bytes}-"));
        }
        let mut response = request.send().await?.error_for_status()?;
        match response.status() {
            StatusCode::OK => bytes = 0, // A server ignoring Range sends the entire file.
            StatusCode::PARTIAL_CONTENT => {
                let expected = format!("bytes {bytes}-{}/{}", self.size - 1, self.size);
                ensure!(
                    response
                        .headers()
                        .get(header::CONTENT_RANGE)
                        .and_then(|r| r.to_str().ok())
                        == Some(expected.as_str()),
                    "Неверный диапазон загрузки"
                );
            }
            _ => anyhow::bail!("Неожиданный ответ GitHub"),
        }
        let mut file = fs::OpenOptions::new()
            .create(true)
            .write(true)
            .append(bytes > 0)
            .truncate(bytes == 0)
            .open(part)
            .await?;
        let report = |bytes| {
            progress(Progress {
                bytes,
                total: self.size,
                retry: 0,
            })
        };
        report(bytes);
        let mut last = Instant::now();
        while let Some(chunk) = response.chunk().await? {
            bytes += chunk.len() as u64;
            ensure!(bytes <= self.size, "Размер файла превышает ожидаемый");
            file.write_all(&chunk).await?;
            if last.elapsed() >= Duration::from_millis(350) {
                report(bytes);
                last = Instant::now();
            }
        }
        file.flush().await?;
        report(bytes);
        ensure!(bytes == self.size, "Соединение прервано");
        Ok(())
    }

    async fn download(&self, dest: &Path, progress: impl Fn(Progress)) -> Result<()> {
        if self.verified(dest).await? {
            return Ok(());
        }
        let part = dest.with_extension("part");
        let client = Client::builder()
            .user_agent("Linky")
            .connect_timeout(Duration::from_secs(20))
            .read_timeout(Duration::from_secs(45))
            .build()?;
        for retry in 0..=4 {
            match self.transfer(&client, &part, &progress).await {
                Ok(()) if self.verified(&part).await? => {
                    fs::rename(&part, dest).await?;
                    return Ok(());
                }
                Ok(()) => {
                    fs::remove_file(&part).await?;
                    if retry > 0 {
                        anyhow::bail!("Не совпала контрольная сумма обновления");
                    }
                }
                Err(err) if retry == 4 || err.is::<std::io::Error>() => return Err(err),
                Err(_) => {}
            }
            let bytes = fs::metadata(&part).await.map(|m| m.len()).unwrap_or(0);
            progress(Progress {
                bytes,
                total: self.size,
                retry: retry + 1,
            });
            tokio::time::sleep(Duration::from_secs(1 << retry)).await;
        }
        unreachable!()
    }
}

fn display(err: anyhow::Error) -> String {
    if err.is::<reqwest::Error>() {
        "GitHub недоступен. Проверьте соединение и повторите попытку.".into()
    } else {
        err.to_string()
    }
}

#[tauri::command]
pub async fn check_app_update(
    app: AppHandle,
    client: tauri::State<'_, Client>,
) -> Result<Option<String>, String> {
    async {
        let mut update = UPDATE.try_lock()?;
        let release: Release = client
            .get(format!(
                "https://api.github.com/repos/{REPO}/releases/latest"
            ))
            .timeout(Duration::from_secs(45))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        let tag = release.tag_name;
        let latest = tag.strip_prefix('v').context("Неверная версия релиза")?;
        let newer = version(latest)? > version(&app.package_info().version.to_string())?;
        let dir = app.path().app_cache_dir()?.join("updates");
        let asset = if newer {
            let url = format!("https://github.com/{REPO}/releases/download/{tag}/{SETUP}");
            let asset = release
                .assets
                .into_iter()
                .find(|a| a.name == SETUP && a.browser_download_url == url && a.size > 0)
                .context("В релизе пока нет установщика")?;
            asset.hash()?;
            Some(asset)
        } else {
            None
        };
        // Only discard this updater's own obsolete installer files.
        if let Ok(mut entries) = fs::read_dir(&dir).await {
            let keep = asset.as_ref().and_then(|a| a.hash().ok());
            while let Ok(Some(entry)) = entries.next_entry().await {
                let path = entry.path();
                if let Some(hash) = path
                    .file_stem()
                    .and_then(|n| n.to_str())
                    .and_then(|n| n.strip_prefix("Linky-"))
                {
                    if Some(hash) != keep
                        && hash.len() == 64
                        && hash.bytes().all(|c| c.is_ascii_hexdigit())
                        && matches!(
                            path.extension().and_then(|e| e.to_str()),
                            Some("exe" | "part")
                        )
                    {
                        let _ = fs::remove_file(path).await;
                    }
                }
            }
        }
        *update = asset;
        Ok(newer.then(|| latest.to_owned()))
    }
    .await
    .map_err(display)
}

#[tauri::command]
pub async fn download_app_update(
    app: AppHandle,
    progress: Channel<Progress>,
) -> Result<bool, String> {
    async {
        let update = UPDATE.try_lock()?;
        let asset = update.as_ref().context("Сначала проверьте обновления")?;
        let path = asset.path(&app)?;
        fs::create_dir_all(path.parent().unwrap()).await?;
        tokio::select! {
            _ = PAUSE.notified() => Ok(false),
            result = asset.download(&path, |p| { let _ = progress.send(p); }) => result.map(|_| true),
        }
    }.await.map_err(display)
}

#[tauri::command]
pub fn pause_app_update() {
    PAUSE.notify_waiters();
}

#[tauri::command]
pub async fn install_app_update(app: AppHandle) -> Result<(), String> {
    async {
        let update = UPDATE.try_lock()?;
        let asset = update.as_ref().context("Сначала проверьте обновления")?;
        let path = asset.path(&app)?;
        ensure!(
            asset.verified(&path).await?,
            "Проверка установщика не пройдена. Повторите загрузку."
        );
        let exe = std::env::current_exe()?;
        std::process::Command::new(&path)
            .env("LINKY_UPDATE_DIR", exe.parent().unwrap())
            .current_dir(path.parent().unwrap())
            .spawn()
            .context("Не удалось запустить установщик")?;
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_millis(600)).await;
            app.exit(0);
        });
        Ok(())
    }
    .await
    .map_err(display)
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::{io::AsyncWriteExt, net::TcpListener};

    #[tokio::test]
    async fn resumes_after_disconnect_and_verifies_before_rename() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let data = b"1234567890";
        let asset = Asset {
            browser_download_url: format!("http://{}/", listener.local_addr().unwrap()),
            name: SETUP.into(),
            size: data.len() as u64,
            digest: Some(format!("sha256:{:x}", Sha256::digest(data))),
        };
        let server = tokio::spawn(async move {
            for i in 0..2 {
                let (mut conn, _) = listener.accept().await.unwrap();
                let mut buf = vec![0; 4096];
                let n = conn.read(&mut buf).await.unwrap();
                let header = String::from_utf8_lossy(&buf[..n]).to_lowercase();
                let response = if i == 0 {
                    "HTTP/1.1 200 OK\r\nContent-Length: 10\r\nConnection: close\r\n\r\n1234"
                } else {
                    assert!(header.contains("range: bytes=4-"));
                    "HTTP/1.1 206 Partial Content\r\nContent-Length: 6\r\nContent-Range: bytes 4-9/10\r\n\r\n567890"
                };
                conn.write_all(response.as_bytes()).await.unwrap();
            }
        });
        let path = std::env::temp_dir().join(format!("{}.test", uuid::Uuid::new_v4()));
        asset.download(&path, |_| {}).await.unwrap();
        server.await.unwrap();
        assert!(!path.with_extension("part").exists());
        assert!(asset.verified(&path).await.unwrap());
        fs::write(&path, b"0000000000").await.unwrap();
        assert!(!asset.verified(&path).await.unwrap());
        fs::remove_file(path).await.unwrap();
    }

    #[tokio::test]
    async fn range_ignored_replaces_partial_file() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let asset = Asset {
            browser_download_url: format!("http://{}/", listener.local_addr().unwrap()),
            name: SETUP.into(),
            size: 5,
            digest: None,
        };
        tokio::spawn(async move {
            let (mut conn, _) = listener.accept().await.unwrap();
            conn.read(&mut [0; 4096]).await.unwrap();
            conn.write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello")
                .await
                .unwrap();
        });
        let part = std::env::temp_dir().join(format!("{}.part", uuid::Uuid::new_v4()));
        fs::write(&part, b"bad").await.unwrap();
        asset
            .transfer(&Client::new(), &part, &|_| {})
            .await
            .unwrap();
        assert_eq!(fs::read(&part).await.unwrap(), b"hello");
        fs::remove_file(part).await.unwrap();
    }
}
