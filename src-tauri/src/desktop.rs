use std::sync::Mutex;
use tauri::{AppHandle, Emitter, Manager, PhysicalPosition, WebviewUrl, WebviewWindowBuilder};
use tauri_plugin_global_shortcut::{GlobalShortcutExt, ShortcutState};

#[derive(Default)]
pub struct Incoming(Mutex<Vec<String>>);

pub fn queue(app: &AppHandle, args: Vec<String>) {
    let state = app.state::<Incoming>();
    let mut links = state.0.lock().unwrap();
    links.extend(
        args.into_iter()
            .skip(1)
            .filter(|s| s.len() <= 8192 && (s.starts_with("https://") || s.starts_with("http://"))),
    );
    drop(links);
    let _ = app.emit_to("main", "incoming", ());
}

#[tauri::command]
pub fn take_links(state: tauri::State<Incoming>) -> Vec<String> {
    std::mem::take(&mut *state.0.lock().unwrap())
}

#[tauri::command]
pub async fn mini_hotkey(app: AppHandle, active: bool) -> Result<(), String> {
    let manager = app.global_shortcut();
    let shortcut = "Alt+Shift+KeyO";
    if active && !manager.is_registered(shortcut) {
        manager
            .on_shortcut(shortcut, |app, _, event| {
                if event.state == ShortcutState::Pressed {
                    let _ = app.emit_to("main", "mini-toggle", ());
                }
            })
            .map_err(|e| e.to_string())?;
    } else if !active && manager.is_registered(shortcut) {
        manager.unregister(shortcut).map_err(|e| e.to_string())?;
    }
    Ok(())
}

pub fn restore(app: &AppHandle) {
    if let Some(main) = app.get_window("main") {
        let _ = main.unminimize();
        let _ = main.show();
        let _ = main.set_focus();
    }
    if let Some(panel) = app.get_window("mini") {
        let _ = panel.hide();
    }
}

#[tauri::command]
pub async fn mini_window(
    app: AppHandle,
    action: String,
    corner: String,
    video_mode: Option<bool>,
) -> Result<(), String> {
    static GUARD: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
    let _guard = GUARD.lock().await;
    if action == "restore" {
        restore(&app);
        return Ok(());
    }
    if action == "hide" {
        if let Some(panel) = app.get_window("mini") {
            let _ = panel.hide();
        }
        return Ok(());
    }
    let main = app.get_window("main").ok_or("Окно закрыто")?;
    let expanded = video_mode.unwrap_or(true);
    let result: anyhow::Result<()> = async {
        let monitor = main
            .current_monitor()?
            .or(main.primary_monitor()?)
            .ok_or_else(|| anyhow::anyhow!("Нет монитора"))?;
        let (base_w, base_h) = if expanded { (416., 234.) } else { (404., 116.) };
        let panel = match app.get_webview_window("mini") {
            Some(panel) => panel,
            None => WebviewWindowBuilder::new(&app, "mini", WebviewUrl::App("index.html".into()))
                .title("Linky · Мини-плеер")
                .inner_size(base_w, base_h)
                .visible(false)
                .focused(false)
                .decorations(false)
                .resizable(false)
                .transparent(true)
                .shadow(false)
                .always_on_top(true)
                .skip_taskbar(true)
                .build()?,
        };
        let area = monitor.work_area();
        let scale = monitor.scale_factor();
        let margin = (18. * scale).round() as i32;
        let width = (base_w * scale).round() as i32;
        let height = (base_h * scale).round() as i32;
        let x = area.position.x
            + if corner.starts_with("Справа") {
                area.size.width as i32 - width - margin
            } else {
                margin
            };
        let y = area.position.y
            + if corner.ends_with("сверху") {
                margin
            } else {
                area.size.height as i32 - height - margin
            };
        panel.set_size(tauri::PhysicalSize::new(width as u32, height as u32))?;
        if action != "resize" {
            panel.set_position(PhysicalPosition::new(x, y))?;
            if !main.is_minimized()? {
                main.minimize()?;
            }
            panel.show()?;
        } else {
            panel.set_position(PhysicalPosition::new(x, y))?;
        }
        Ok(())
    }
    .await;
    result.map_err(|e| e.to_string())
}

pub fn clamp_mini(window: &tauri::Window) {
    let Ok(pos) = window.outer_position() else {
        return;
    };
    let Ok(size) = window.outer_size() else {
        return;
    };
    let monitor = window
        .current_monitor()
        .ok()
        .flatten()
        .or_else(|| window.primary_monitor().ok().flatten());
    let Some(monitor) = monitor else {
        return;
    };
    let area = monitor.work_area();
    let min_x = area.position.x;
    let min_y = area.position.y;
    let max_x = area.position.x + (area.size.width as i32 - size.width as i32).max(0);
    let max_y = area.position.y + (area.size.height as i32 - size.height as i32).max(0);
    let clamped_x = pos.x.clamp(min_x, max_x);
    let clamped_y = pos.y.clamp(min_y, max_y);
    if clamped_x != pos.x || clamped_y != pos.y {
        let _ = window.set_position(PhysicalPosition::new(clamped_x, clamped_y));
    }
}

#[tauri::command]
pub fn mini_emit(app: AppHandle, target: String, event: String, payload: serde_json::Value) {
    if matches!(target.as_str(), "main" | "mini") {
        let _ = app.emit_to(&target, &event, payload);
    }
}
