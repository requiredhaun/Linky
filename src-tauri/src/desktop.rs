use std::sync::Mutex;
use tauri::{window::WindowBuilder, AppHandle, Emitter, Manager, PhysicalPosition, Window};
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
}

// Move the existing WebView2 controller. The media element, MSE buffer,
// audio graph and any in-flight requests stay alive across window changes.
fn move_player(app: &AppHandle, target: &Window) -> anyhow::Result<()> {
    // Reparent takes Wry's window-id lock. Take it on the event loop so
    // pending resize/focus callbacks cannot contend with an IPC worker.
    let (tx, rx) = std::sync::mpsc::channel();
    let destination = target.clone();
    app.run_on_main_thread(move || {
        let _ = tx.send(attach_view(&destination));
    })?;
    rx.recv()?
}

fn attach_view(target: &Window) -> anyhow::Result<()> {
    let app = target.app_handle();
    let view = app
        .get_webview("main")
        .ok_or_else(|| anyhow::anyhow!("Плеер закрыт"))?;
    if view.window().label() != target.label() {
        view.reparent(target)?;
    }
    view.set_size(target.inner_size()?)?;
    for (name, child) in app.webviews() {
        if name.starts_with("player-") && child.window().label() != target.label() {
            child.reparent(target)?;
        }
    }
    Ok(())
}

#[tauri::command]
pub async fn mini_window(
    app: AppHandle,
    action: String,
    corner: String,
    video_mode: Option<bool>,
    aspect: Option<f64>,
) -> Result<(), String> {
    static GUARD: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
    let _guard = GUARD.lock().await;
    static LAST_CORNER: Mutex<String> = Mutex::new(String::new());
    let main = app.get_window("main").ok_or("Окно закрыто")?;
    let result: anyhow::Result<()> = (|| {
        if action == "restore" || action == "hide" {
            if action == "restore" {
                restore(&app);
            }
            move_player(&app, &main)?;
            if let Some(panel) = app.get_window("mini") {
                panel.hide()?;
            }
            return Ok(());
        }
        let expanded = video_mode.unwrap_or(true);
        let ratio = if expanded {
            aspect
                .filter(|n| n.is_finite() && *n > 0.)
                .unwrap_or(16. / 9.)
        } else {
            0.
        };
        if action == "aspect"
            && app
                .get_webview("main")
                .is_none_or(|v| v.window().label() != "mini")
        {
            return Ok(());
        }
        let panel = match app.get_window("mini") {
            Some(panel) => panel,
            None => WindowBuilder::new(&app, "mini")
                .title("Linky · Мини-плеер")
                .inner_size(416., 234.)
                .min_inner_size(320., 180.)
                .visible(false)
                .focused(false)
                .decorations(false)
                .resizable(true)
                .maximizable(false)
                .shadow(false)
                .always_on_top(true)
                .skip_taskbar(true)
                .build()?,
        };
        let resize = action == "resize" || action == "aspect";
        let keep_position = resize || *LAST_CORNER.lock().unwrap() == corner;
        let monitor = if keep_position { &panel } else { &main }
            .current_monitor()?
            .or(main.primary_monitor()?)
            .ok_or_else(|| anyhow::anyhow!("Нет монитора"))?;
        let area = monitor.work_area();
        let scale = monitor.scale_factor();
        let margin = (18. * scale).round() as i32;
        let old_pos = panel.outer_position()?;
        let old_size = panel.inner_size()?;
        let (width, height) = crate::sizing::fit(
            old_size.width as f64,
            ratio,
            scale,
            area.size.width,
            area.size.height,
        );
        let left = area.position.x;
        let top = area.position.y;
        let right = left + (area.size.width - width) as i32;
        let bottom = top + (area.size.height - height) as i32;
        let x = if keep_position {
            old_pos.x
        } else if corner.starts_with("Справа") {
            right - margin
        } else {
            left + margin
        };
        let y = if keep_position {
            if old_pos.y - top > bottom - old_pos.y {
                old_pos.y + old_size.height as i32 - height as i32
            } else {
                old_pos.y
            }
        } else if corner.ends_with("сверху") {
            top + margin
        } else {
            bottom - margin
        };
        let (min_w, min_h) =
            crate::sizing::fit(0., ratio, scale, area.size.width, area.size.height);
        panel.set_min_size(Some(tauri::PhysicalSize::new(min_w, min_h)))?;
        crate::sizing::install(&panel, ratio)?;
        panel.set_size(tauri::PhysicalSize::new(width, height))?;
        panel.set_position(PhysicalPosition::new(
            x.clamp(left, right),
            y.clamp(top, bottom),
        ))?;
        if resize {
            move_player(&app, &panel)?;
        } else {
            move_player(&app, &panel)?;
            panel.show()?;
            *LAST_CORNER.lock().unwrap() = corner;
            if !main.is_minimized()? {
                main.minimize()?;
            }
        }
        Ok(())
    })();
    if result.is_err() && action == "show" {
        restore(&app);
        let _ = move_player(&app, &main);
        if let Some(panel) = app.get_window("mini") {
            let _ = panel.hide();
        }
    }
    result.map_err(|e| e.to_string())
}
