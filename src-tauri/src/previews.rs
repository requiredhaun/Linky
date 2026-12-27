use anyhow::Result;
use std::path::Path;
use tauri::Manager;
use tokio::fs;
async fn prune(dir: &Path, limit: u64) -> Result<u64> {
    fs::create_dir_all(dir).await?;
    let mut files = fs::read_dir(dir).await?;
    let mut size = 0;
    let mut paths = Vec::new();
    while let Some(file) = files.next_entry().await? {
        if file.path().extension().is_some_and(|ext| ext == "jpg") {
            let m = file.metadata().await?;
            paths.push((m.modified()?, file.path(), m.len()));
            size += m.len();
        }
    }
    paths.sort_unstable();
    for (_, path, n) in paths {
        if size <= limit {
            break;
        }
        if fs::remove_file(path).await.is_ok() {
            size -= n
        }
    }
    Ok(size)
}
#[tauri::command]
pub async fn cache(app: tauri::AppHandle, limit: u64) -> Result<u64, String> {
    let dir = app
        .path()
        .app_cache_dir()
        .map_err(|e| e.to_string())?
        .join("previews");
    prune(&dir, limit).await.map_err(|e| e.to_string())
}
