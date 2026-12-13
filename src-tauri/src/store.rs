use anyhow::{bail, Result};
use rusqlite::{params, Connection};
use serde_json::{json, Value};
use std::{
    fs,
    path::{Path, PathBuf},
    sync::Mutex,
};

#[derive(Clone, Debug)]
pub enum CookieSource {
    File(PathBuf),
    Browser(String),
}

pub struct Store {
    root: PathBuf,
    dir: Mutex<PathBuf>,
    db: Mutex<Connection>,
}

fn cookie_slug(platform: &str) -> Result<&'static str> {
    match platform {
        "YouTube" => Ok("youtube"),
        "VK Видео" => Ok("vk"),
        _ => bail!("Платформа не поддерживает cookies"),
    }
}

fn cookie_prefix(platform: &str) -> Option<&'static str> {
    match platform {
        "YouTube" => Some("yt"),
        "VK Видео" => Some("vk"),
        _ => None,
    }
}

fn valid_cookies_txt(text: &str) -> bool {
    let mut has_entry = false;
    for line in text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if trimmed.starts_with("# Netscape HTTP Cookie File")
            || trimmed.starts_with("# HTTP Cookie File")
        {
            has_entry = true;
            continue;
        }
        if trimmed.starts_with('#') && !trimmed.starts_with("#HttpOnly_") {
            continue;
        }
        let cols: Vec<&str> = line.split('\t').collect();
        if cols.len() >= 7 {
            has_entry = true;
            break;
        }
    }
    has_entry
}

impl Store {
    pub fn open(root: PathBuf) -> Result<Self> {
        fs::create_dir_all(&root)?;
        let location = root.join("location");
        let dir = if location.exists() {
            PathBuf::from(fs::read_to_string(location)?)
        } else {
            root.clone()
        };
        fs::create_dir_all(&dir)?;
        let db = Connection::open(dir.join("linky.sqlite"))?;
        db.execute_batch(
            "CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY,value TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS library(key TEXT PRIMARY KEY,value TEXT NOT NULL);",
        )?;
        Ok(Self {
            root,
            dir: Mutex::new(dir),
            db: Mutex::new(db),
        })
    }

    pub fn data_dir(&self) -> PathBuf {
        self.dir.lock().unwrap().clone()
    }

    fn cookies_dir(&self) -> PathBuf {
        self.data_dir().join("cookies")
    }

    fn cookie_file_path(&self, platform: &str) -> Result<PathBuf> {
        Ok(self.cookies_dir().join(format!("{}.txt", cookie_slug(platform)?)))
    }

    pub fn setting(&self, key: &str) -> Option<Value> {
        let db = self.db.lock().unwrap();
        let raw: String = db
            .query_row(
                "SELECT value FROM settings WHERE key = ?1",
                params![key],
                |row| row.get(0),
            )
            .ok()?;
        serde_json::from_str(&raw).ok()
    }

    pub fn safe_search(&self) -> bool {
        self.setting("safe")
            .and_then(|v| v.as_bool())
            .unwrap_or(true)
    }

    pub fn ffmpeg_override(&self) -> Option<PathBuf> {
        let path = self
            .setting("ffmpegPath")
            .and_then(|v| v.as_str().map(str::trim).map(str::to_owned))?;
        if path.is_empty() {
            return None;
        }
        let pb = PathBuf::from(path);
        if pb.is_file() {
            Some(pb)
        } else {
            None
        }
    }

    pub fn cookie_arg(&self, platform: &str) -> Option<CookieSource> {
        let prefix = cookie_prefix(platform)?;
        let mode = self
            .setting(&format!("{prefix}CookieMode"))
            .and_then(|v| v.as_str().map(str::to_owned))
            .unwrap_or_else(|| "none".into());
        match mode.as_str() {
            "file" => {
                let path = self.cookie_file_path(platform).ok()?;
                if path.is_file() && fs::metadata(&path).map(|m| m.len() > 0).unwrap_or(false) {
                    Some(CookieSource::File(path))
                } else {
                    None
                }
            }
            "browser" => {
                let browser = self
                    .setting(&format!("{prefix}CookieBrowser"))
                    .and_then(|v| v.as_str().map(str::to_owned))?;
                if matches!(browser.as_str(), "chrome" | "edge" | "firefox") {
                    Some(CookieSource::Browser(browser))
                } else {
                    None
                }
            }
            _ => None,
        }
    }

    fn import_cookies_bytes(&self, platform: &str, bytes: &[u8]) -> Result<()> {
        if bytes.is_empty() || bytes.len() > 10 * 1024 * 1024 {
            bail!("Файл cookies пуст или превышает 10 МБ")
        }
        let text = std::str::from_utf8(bytes)
            .map_err(|_| anyhow::anyhow!("Файл cookies.txt должен быть в кодировке UTF-8"))?;
        if !valid_cookies_txt(text) {
            bail!("Неверный формат файла. Ожидается Netscape cookies.txt")
        }
        let dir = self.cookies_dir();
        fs::create_dir_all(&dir)?;
        let target = self.cookie_file_path(platform)?;
        let temp = target.with_extension("tmp");
        fs::write(&temp, bytes)?;
        fs::rename(temp, target)?;
        Ok(())
    }

    fn remove_cookies(&self, platform: &str) -> Result<()> {
        let target = self.cookie_file_path(platform)?;
        if target.exists() {
            let _ = fs::remove_file(target);
        }
        Ok(())
    }

    fn move_to(&self, dir: PathBuf) -> Result<()> {
        let mut db = self.db.lock().unwrap();
        let new = dir.join("linky.sqlite");
        if new.exists() {
            bail!("В этой папке уже есть база Linky")
        }
        db.execute("VACUUM INTO ?1", [new.to_string_lossy()])?;
        let copy = Connection::open(&new)?;
        let old_dir = self.dir.lock().unwrap().clone();
        let old_cookies = old_dir.join("cookies");
        if old_cookies.is_dir() {
            let new_cookies = dir.join("cookies");
            let _ = fs::create_dir_all(&new_cookies);
            if let Ok(entries) = fs::read_dir(&old_cookies) {
                for entry in entries.flatten() {
                    let src = entry.path();
                    if src.is_file() {
                        if let Some(name) = src.file_name() {
                            let _ = fs::copy(&src, new_cookies.join(name));
                        }
                    }
                }
            }
        }
        let location = self.root.join("location");
        let temp = self.root.join("location.tmp");
        fs::write(&temp, dir.to_string_lossy().as_bytes())?;
        fs::rename(temp, location)?;
        *self.dir.lock().unwrap() = dir;
        *db = copy;
        Ok(())
    }

    fn read(&self) -> Result<Value> {
        let db = self.db.lock().unwrap();
        let mut state = json!({"prefs":{},"path":db.path().unwrap_or_default()});
        for table in ["settings", "library"] {
            let mut statement = db.prepare(&format!("SELECT key,value FROM {table}"))?;
            let mut rows = statement.query([])?;
            while let Some(row) = rows.next()? {
                let key: String = row.get(0)?;
                let value = serde_json::from_str(&row.get::<_, String>(1)?)?;
                if table == "settings" {
                    state["prefs"][key] = value
                } else {
                    state[key] = value
                }
            }
        }
        // Validate that saved file-mode cookies still exist locally on disk.
        for (platform, prefix) in [("YouTube", "yt"), ("VK Видео", "vk")] {
            let mode_key = format!("{prefix}CookieMode");
            if state["prefs"][&mode_key] == "file" {
                let exists = self
                    .cookie_file_path(platform)
                    .map(|p| p.is_file())
                    .unwrap_or(false);
                if !exists {
                    state["prefs"][&mode_key] = json!("none");
                    state["prefs"][format!("{prefix}CookieFile")] = json!("");
                }
            }
        }
        Ok(state)
    }

    fn write(&self, data: Value) -> Result<()> {
        let mut db = self.db.lock().unwrap();
        let tx = db.transaction()?;
        if let Some(obj) = data.as_object() {
            for (key, value) in obj {
                if key == "prefs" {
                    tx.execute("DELETE FROM settings", [])?;
                    for (k, v) in value.as_object().unwrap() {
                        tx.execute(
                            "INSERT INTO settings VALUES(?1,?2)",
                            params![k, v.to_string()],
                        )?;
                    }
                } else if matches!(
                    key.as_str(),
                    "history" | "lists" | "queries" | "tabs" | "active" | "likes" | "channels"
                ) {
                    tx.execute(
                        "INSERT OR REPLACE INTO library VALUES(?1,?2)",
                        params![key, value.to_string()],
                    )?;
                }
            }
        }
        tx.commit()?;
        Ok(())
    }
}

#[tauri::command]
pub fn load(store: tauri::State<Store>) -> Result<Value, String> {
    store.read().map_err(|e| e.to_string())
}

#[tauri::command]
pub fn save(store: tauri::State<Store>, data: Value) -> Result<(), String> {
    store.write(data).map_err(|e| e.to_string())
}

#[tauri::command]
pub async fn cookie_import(
    store: tauri::State<'_, Store>,
    platform: String,
) -> Result<Option<String>, String> {
    let Some(file) = rfd::AsyncFileDialog::new()
        .set_title("Выберите файл cookies.txt")
        .add_filter("Cookies (Netscape)", &["txt"])
        .pick_file()
        .await
    else {
        return Ok(None);
    };
    let name = file.file_name();
    let bytes = file.read().await;
    store
        .import_cookies_bytes(&platform, &bytes)
        .map_err(|e| e.to_string())?;
    Ok(Some(name))
}

#[tauri::command]
pub fn cookie_clear(store: tauri::State<Store>, platform: String) -> Result<(), String> {
    store.remove_cookies(&platform).map_err(|e| e.to_string())
}

#[tauri::command]
pub fn cookie_browsers() -> Vec<String> {
    let mut found = Vec::new();
    if let Ok(local) = std::env::var("LOCALAPPDATA") {
        let local_path = Path::new(&local);
        if local_path.join("Google").join("Chrome").join("User Data").is_dir() {
            found.push("chrome".into());
        }
        if local_path
            .join("Microsoft")
            .join("Edge")
            .join("User Data")
            .is_dir()
        {
            found.push("edge".into());
        }
    }
    if let Ok(roaming) = std::env::var("APPDATA") {
        if Path::new(&roaming)
            .join("Mozilla")
            .join("Firefox")
            .join("Profiles")
            .is_dir()
        {
            found.push("firefox".into());
        }
    }
    found
}

#[tauri::command]
pub async fn pick_ffmpeg() -> Result<Option<String>, String> {
    let Some(file) = rfd::AsyncFileDialog::new()
        .set_title("Выберите исполняемый файл ffmpeg")
        .add_filter("Исполняемый файл", &["exe"])
        .pick_file()
        .await
    else {
        return Ok(None);
    };
    let path = file.path().to_path_buf();
    let out = tokio::process::Command::new(&path)
        .creation_flags(0x08000000)
        .arg("-version")
        .output()
        .await
        .map_err(|_| "Не удалось запустить выбранный файл".to_owned())?;
    let stdout = String::from_utf8_lossy(&out.stdout);
    if !out.status.success() || !stdout.to_lowercase().contains("ffmpeg") {
        return Err("Выбранный файл не является рабочей сборкой ffmpeg".into());
    }
    Ok(Some(path.to_string_lossy().into_owned()))
}

#[tauri::command]
pub async fn file_action(
    store: tauri::State<'_, Store>,
    action: String,
    data: Value,
) -> Result<Value, String> {
    let dialog = rfd::AsyncFileDialog::new().add_filter("Linky", &["json"]);
    match action.as_str() {
        "move" => {
            if let Some(dir) = rfd::AsyncFileDialog::new().pick_folder().await {
                store
                    .move_to(dir.path().into())
                    .map_err(|e| e.to_string())?;
                return load(store);
            }
        }
        "export" => {
            if let Some(file) = dialog.set_file_name("Linky.json").save_file().await {
                file.write(data.to_string().as_bytes())
                    .await
                    .map_err(|e| e.to_string())?;
                return Ok(json!(true));
            }
        }
        "import" => {
            if let Some(file) = dialog.pick_file().await {
                return serde_json::from_slice(&file.read().await)
                    .map_err(|_| "Некорректный файл Linky".into());
            }
        }
        _ => (),
    }
    Ok(Value::Null)
}
