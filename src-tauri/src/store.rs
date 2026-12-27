use anyhow::{bail, Result};
use rusqlite::{params, Connection};
use serde_json::{json, Value};
use std::{fs, path::PathBuf, sync::Mutex};

pub struct Store {
    root: PathBuf,
    dir: Mutex<PathBuf>,
    db: Mutex<Connection>,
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
        CREATE TABLE IF NOT EXISTS library(key TEXT PRIMARY KEY,value TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS library_before_cinema AS SELECT * FROM library;",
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

    fn move_to(&self, dir: PathBuf) -> Result<()> {
        let mut db = self.db.lock().unwrap();
        let new = dir.join("linky.sqlite");
        if new.exists() {
            bail!("В этой папке уже есть база Linky")
        }
        db.execute("VACUUM INTO ?1", [new.to_string_lossy()])?;
        let copy = Connection::open(&new)?;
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
        Ok(state)
    }

    fn write(&self, data: Value) -> Result<()> {
        let mut db = self.db.lock().unwrap();
        let tx = db.transaction()?;
        if let Some(obj) = data.as_object() {
            for (key, value) in obj {
                if key == "prefs" {
                    tx.execute("DELETE FROM settings", [])?;
                    for (k, v) in value
                        .as_object()
                        .ok_or_else(|| anyhow::anyhow!("Повреждены настройки"))?
                    {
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
pub fn clear_archive(store: tauri::State<Store>) -> Result<(), String> {
    store
        .db
        .lock()
        .unwrap()
        .execute("DROP TABLE IF EXISTS library_before_cinema", [])
        .map(|_| ())
        .map_err(|e| e.to_string())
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
