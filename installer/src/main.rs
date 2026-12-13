#![windows_subsystem = "windows"]

use serde_json::json;
use std::{
    fs,
    io::{Cursor, Read, Write},
    os::windows::process::CommandExt,
    path::{Path, PathBuf},
    process::Command,
};
use tauri::{AppHandle, Emitter};

const PAYLOAD_ZIP: &[u8] = include_bytes!("../payload.zip");
const CREATE_NO_WINDOW: u32 = 0x08000000;

fn payload() -> Result<(zip::ZipArchive<Cursor<&'static [u8]>>, u64), String> {
    let mut archive = zip::ZipArchive::new(Cursor::new(PAYLOAD_ZIP))
        .map_err(|e| format!("Не удалось открыть архив Linky. {e}"))?;
    let mut bytes = 0;
    for i in 0..archive.len() {
        bytes += archive.by_index(i).map_err(|e| e.to_string())?.size();
    }
    Ok((archive, bytes))
}

#[tauri::command]
fn setup_info() -> Result<serde_json::Value, String> {
    let base = std::env::var("LOCALAPPDATA").unwrap_or_else(|_| "C:\\Users\\Public".into());
    let dir = std::env::var_os("LINKY_UPDATE_DIR")
        .map(PathBuf::from)
        .filter(|dir| dir.is_absolute() && dir.join("Linky.exe").is_file())
        .unwrap_or_else(|| PathBuf::from(base).join("Linky"));
    let (_, bytes) = payload()?;
    Ok(json!({
        "dir": dir,
        "version": env!("CARGO_PKG_VERSION"),
        "size": bytes.div_ceil(1024 * 1024)
    }))
}

#[tauri::command]
fn pick_dir(current: String) -> Option<String> {
    let mut dlg = rfd::FileDialog::new().set_title("Выберите папку для установки Linky");
    let p = PathBuf::from(&current);
    if p.exists() {
        dlg = dlg.set_directory(p);
    }
    dlg.pick_folder().map(|dir| {
        if dir
            .file_name()
            .and_then(|n| n.to_str())
            .is_some_and(|n| n.eq_ignore_ascii_case("Linky"))
        {
            dir.to_string_lossy().into_owned()
        } else {
            dir.join("Linky").to_string_lossy().into_owned()
        }
    })
}

fn emit_progress(app: &AppHandle, percent: u8, stage: &str, detail: &str) {
    let _ = app.emit(
        "install-progress",
        json!({ "percent": percent, "stage": stage, "detail": detail }),
    );
}

fn create_shortcut(lnk_path: &Path, target_exe: &Path, work_dir: &Path) {
    let lnk = lnk_path.to_string_lossy().replace('\'', "''");
    let tgt = target_exe.to_string_lossy().replace('\'', "''");
    let wd = work_dir.to_string_lossy().replace('\'', "''");
    let script = format!(
        "$ws = New-Object -ComObject WScript.Shell; \
         $s = $ws.CreateShortcut('{lnk}'); \
         $s.TargetPath = '{tgt}'; \
         $s.WorkingDirectory = '{wd}'; \
         $s.IconLocation = '{tgt},0'; \
         $s.Save()"
    );
    let _ = Command::new("powershell")
        .creation_flags(CREATE_NO_WINDOW)
        .args([
            "-NoProfile",
            "-ExecutionPolicy",
            "Bypass",
            "-Command",
            &script,
        ])
        .status();
}

fn register_uninstall(install_dir: &Path, exe_path: &Path) {
    let key = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Uninstall\Linky";
    let dir_s = install_dir.to_string_lossy();
    let exe_s = exe_path.to_string_lossy();
    let pairs = [
        ("DisplayName", "Linky"),
        ("DisplayVersion", env!("CARGO_PKG_VERSION")),
        ("Publisher", "Linky"),
        ("InstallLocation", dir_s.as_ref()),
        ("DisplayIcon", exe_s.as_ref()),
    ];
    for (name, val) in pairs {
        let _ = Command::new("reg")
            .creation_flags(CREATE_NO_WINDOW)
            .args(["add", key, "/v", name, "/t", "REG_SZ", "/d", val, "/f"])
            .status();
    }
}

fn unpack(target: &Path, mut progress: impl FnMut(u8, &str, &str)) -> Result<(), String> {
    if !target.is_absolute() || target.parent().is_none() {
        return Err("Выберите папку для Linky на диске.".into());
    }
    let (mut archive, total) = payload()?;
    progress(2, "Подготовка папки", "");
    fs::create_dir_all(&target).map_err(|e| format!("Не удалось создать папку. {e}"))?;
    let exe = target.join("Linky.exe");
    if exe.exists() && fs::OpenOptions::new().write(true).open(&exe).is_err() {
        return Err("Закройте Linky в выбранной папке и повторите установку.".into());
    }
    let mut done = 0;
    let mut last_pct = 0;
    let mut buf = vec![0; 256 * 1024];
    for i in 0..archive.len() {
        let mut file = archive
            .by_index(i)
            .map_err(|e| format!("Ошибка чтения архива: {e}"))?;
        let Some(rel) = file.enclosed_name().map(PathBuf::from) else {
            continue;
        };
        let out_path = target.join(&rel);
        if file.is_dir() {
            fs::create_dir_all(&out_path)
                .map_err(|e| format!("Не удалось создать подпапку: {e}"))?;
        } else {
            if let Some(parent) = out_path.parent() {
                fs::create_dir_all(parent)
                    .map_err(|e| format!("Не удалось создать подпапку: {e}"))?;
            }
            let mut dst = fs::File::create(&out_path)
                .map_err(|e| format!("Не удалось записать {}: {e}", rel.display()))?;
            loop {
                let n = file
                    .read(&mut buf)
                    .map_err(|e| format!("Ошибка распаковки {}. {e}", rel.display()))?;
                if n == 0 {
                    break;
                }
                dst.write_all(&buf[..n])
                    .map_err(|e| format!("Не удалось записать {}. {e}", rel.display()))?;
                done += n as u64;
                let pct = (3 + 86 * done / total.max(1)) as u8;
                if pct != last_pct {
                    progress(pct, "Распаковка файлов", &rel.to_string_lossy());
                    last_pct = pct;
                }
            }
        }
    }

    Ok(())
}

#[cfg(test)]
#[test]
fn install_into_empty_folder() {
    let path = std::env::temp_dir().join(format!("linky-setup-test-{}", std::process::id()));
    fs::create_dir(&path).unwrap();
    let mut previous = 0;
    unpack(&path, |pct, _, _| {
        assert!(pct >= previous);
        previous = pct;
    })
    .unwrap();
    assert_eq!(previous, 89);
    for filename in [
        "Linky.exe",
        "WebView2Loader.dll",
        "bin/yt-dlp.exe",
        "bin/ffmpeg.exe",
        "bin/whisper-cli.exe",
        "bin/ggml-vulkan.dll",
    ] {
        assert!(path.join(filename).metadata().unwrap().len() > 0);
    }
    fs::remove_dir_all(path).unwrap();
}

#[tauri::command]
async fn run_install(
    app: AppHandle,
    install_dir: String,
    desktop_shortcut: bool,
    start_shortcut: bool,
) -> Result<String, String> {
    tauri::async_runtime::spawn_blocking(move || -> Result<String, String> {
        let target = PathBuf::from(install_dir.trim());
        unpack(&target, |pct, stage, file| {
            emit_progress(&app, pct, stage, file)
        })?;
        let exe_path = target.join("Linky.exe");
        if desktop_shortcut {
            emit_progress(&app, 91, "Создание ярлыка на рабочем столе…", "Linky.lnk");
            if let Ok(profile) = std::env::var("USERPROFILE") {
                let desktop = PathBuf::from(&profile).join("Desktop");
                let onedrive_desktop = PathBuf::from(&profile).join("OneDrive").join("Desktop");
                let desk_dir = if onedrive_desktop.is_dir() {
                    onedrive_desktop
                } else {
                    desktop
                };
                create_shortcut(&desk_dir.join("Linky.lnk"), &exe_path, &target);
            }
        }
        if start_shortcut {
            emit_progress(&app, 95, "Добавление в меню «Пуск»…", "Linky.lnk");
            if let Ok(appdata) = std::env::var("APPDATA") {
                let start_dir = PathBuf::from(appdata)
                    .join("Microsoft")
                    .join("Windows")
                    .join("Start Menu")
                    .join("Programs");
                create_shortcut(&start_dir.join("Linky.lnk"), &exe_path, &target);
            }
        }

        emit_progress(
            &app,
            98,
            "Регистрация приложения в Windows…",
            env!("CARGO_PKG_VERSION"),
        );
        register_uninstall(&target, &exe_path);

        emit_progress(&app, 100, "Установка завершена", "Готово");
        Ok(exe_path.to_string_lossy().into_owned())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
fn launch_app(exe_path: String) -> Result<(), String> {
    let p = PathBuf::from(&exe_path);
    let mut cmd = Command::new(&p);
    if let Some(dir) = p.parent() {
        cmd.current_dir(dir);
    }
    cmd.spawn()
        .map_err(|e| format!("Не удалось запустить Linky: {e}"))?;
    Ok(())
}

fn main() {
    tauri::Builder::default()
        .invoke_handler(tauri::generate_handler![
            setup_info,
            pick_dir,
            run_install,
            launch_app
        ])
        .run(tauri::generate_context!())
        .expect("Не удалось запустить установщик Linky");
}
