use windows_sys::Win32::{
    Foundation::{HWND, LPARAM, LRESULT, RECT, WPARAM},
    Graphics::Gdi::{GetMonitorInfoW, MonitorFromWindow, MONITORINFO, MONITOR_DEFAULTTONEAREST},
    UI::{
        HiDpi::GetDpiForWindow,
        Shell::{DefSubclassProc, RemoveWindowSubclass, SetWindowSubclass},
        WindowsAndMessaging::{
            GetClientRect, GetWindowRect, WMSZ_BOTTOM, WMSZ_BOTTOMLEFT, WMSZ_LEFT, WMSZ_RIGHT,
            WMSZ_TOP, WMSZ_TOPLEFT, WMSZ_TOPRIGHT, WM_ERASEBKGND, WM_MOVING, WM_NCDESTROY,
            WM_SIZING,
        },
    },
};

// An aspect of zero is the audio strip. Its height stays fixed.
pub fn fit(width: f64, aspect: f64, scale: f64, max_w: u32, max_h: u32) -> (u32, u32) {
    let limit = if aspect > 0. {
        (max_w as f64).min(max_h as f64 * aspect)
    } else {
        max_w as f64
    };
    let w = width.max(320. * scale).min(limit);
    let h = if aspect > 0. {
        w / aspect
    } else {
        116. * scale
    };
    (w.round() as u32, (h.round() as u32).min(max_h))
}

fn constrain_inner(
    rect: &mut RECT,
    edge: u32,
    aspect: f64,
    scale: f64,
    area: RECT,
    nc_w: i32,
    nc_h: i32,
) {
    let w = ((rect.right - rect.left) - nc_w).max(1) as f64;
    let h = ((rect.bottom - rect.top) - nc_h).max(1) as f64;
    let width = match edge {
        _ if aspect == 0. => w,
        WMSZ_LEFT | WMSZ_RIGHT => w,
        WMSZ_TOP | WMSZ_BOTTOM => h * aspect,
        // Project a diagonal drag onto the video's aspect ratio.
        _ => (w * aspect + h) * aspect / (aspect * aspect + 1.),
    };
    let left = matches!(edge, WMSZ_LEFT | WMSZ_TOPLEFT | WMSZ_BOTTOMLEFT)
        || (matches!(edge, WMSZ_TOP | WMSZ_BOTTOM)
            && area.right - rect.right < rect.left - area.left);
    let top = matches!(edge, WMSZ_TOP | WMSZ_TOPLEFT | WMSZ_TOPRIGHT)
        || (matches!(edge, WMSZ_LEFT | WMSZ_RIGHT)
            && area.bottom - rect.bottom < rect.top - area.top);
    let max_w = (if left {
        rect.right - area.left
    } else {
        area.right - rect.left
    }) - nc_w;
    let max_h = (if top {
        rect.bottom - area.top
    } else {
        area.bottom - rect.top
    }) - nc_h;
    // A window dragged partly off screen should not shrink below its minimum.
    let area_w = ((area.right - area.left) - nc_w).max(1) as u32;
    let area_h = ((area.bottom - area.top) - nc_h).max(1) as u32;
    let (min_w, min_h) = fit(0., aspect, scale, area_w, area_h);
    let (inner_w, inner_h) = fit(
        width,
        aspect,
        scale,
        max_w.max(min_w as i32) as u32,
        max_h.max(min_h as i32) as u32,
    );
    let outer_w = inner_w as i32 + nc_w;
    let outer_h = inner_h as i32 + nc_h;
    if left {
        rect.left = rect.right - outer_w;
    } else {
        rect.right = rect.left + outer_w;
    }
    if top {
        rect.top = rect.bottom - outer_h;
    } else {
        rect.bottom = rect.top + outer_h;
    }
}

#[cfg(test)]
fn constrain(rect: &mut RECT, edge: u32, aspect: f64, scale: f64, area: RECT) {
    constrain_inner(rect, edge, aspect, scale, area, 0, 0);
}

fn clamp_moving(rect: &mut RECT, area: RECT) {
    let w = rect.right - rect.left;
    let h = rect.bottom - rect.top;
    let max_left = (area.right - w).max(area.left);
    let max_top = (area.bottom - h).max(area.top);
    rect.left = rect.left.clamp(area.left, max_left);
    rect.top = rect.top.clamp(area.top, max_top);
    rect.right = rect.left + w;
    rect.bottom = rect.top + h;
}

// WM_SIZING edits the proposed outer rectangle before Windows moves the
// borderless window. Avoid a feedback loop of corrective resize events.
unsafe extern "system" fn sizing(
    hwnd: HWND,
    msg: u32,
    wp: WPARAM,
    lp: LPARAM,
    id: usize,
    ratio: usize,
) -> LRESULT {
    if msg == WM_ERASEBKGND {
        // Prevent black/white GDI background flashes while dragging edges.
        return 1;
    }
    if msg == WM_SIZING && lp != 0 {
        let mut info: MONITORINFO = std::mem::zeroed();
        info.cbSize = std::mem::size_of::<MONITORINFO>() as u32;
        if GetMonitorInfoW(MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST), &mut info) != 0 {
            let mut wr: RECT = std::mem::zeroed();
            let mut cr: RECT = std::mem::zeroed();
            let (nc_w, nc_h) = if GetWindowRect(hwnd, &mut wr) != 0
                && GetClientRect(hwnd, &mut cr) != 0
            {
                (
                    ((wr.right - wr.left) - (cr.right - cr.left)).max(0),
                    ((wr.bottom - wr.top) - (cr.bottom - cr.top)).max(0),
                )
            } else {
                (0, 0)
            };
            constrain_inner(
                &mut *(lp as *mut RECT),
                wp as u32,
                ratio as f64 / 1e6,
                GetDpiForWindow(hwnd) as f64 / 96.,
                info.rcWork,
                nc_w,
                nc_h,
            );
            return 1;
        }
    } else if msg == WM_MOVING && lp != 0 {
        let mut info: MONITORINFO = std::mem::zeroed();
        info.cbSize = std::mem::size_of::<MONITORINFO>() as u32;
        if GetMonitorInfoW(MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST), &mut info) != 0 {
            clamp_moving(&mut *(lp as *mut RECT), info.rcWork);
            return 1;
        }
    } else if msg == WM_NCDESTROY {
        RemoveWindowSubclass(hwnd, Some(sizing), id);
    }
    DefSubclassProc(hwnd, msg, wp, lp)
}

pub fn install(panel: &tauri::Window, aspect: f64) -> anyhow::Result<()> {
    let handle = panel.hwnd()?.0 as usize;
    let (tx, rx) = std::sync::mpsc::channel();
    panel.run_on_main_thread(move || {
        // Reinstalling the same (procedure, id) pair only updates its ratio.
        let ok = unsafe {
            SetWindowSubclass(
                handle as HWND,
                Some(sizing),
                1,
                (aspect * 1e6).round() as usize,
            )
        };
        let _ = tx.send(ok);
    })?;
    anyhow::ensure!(rx.recv()? != 0, "Не удалось задать пропорции окна");
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn drag_preserves_video_aspect_and_fixed_corner() {
        let area = RECT {
            left: 0,
            top: 0,
            right: 1920,
            bottom: 1080,
        };
        for r in [16. / 9., 9. / 16., 4. / 3., 2.4] {
            for edge in 1..=8 {
                let mut rect = RECT {
                    left: 18,
                    top: 455,
                    right: 520,
                    bottom: 1062,
                };
                constrain(&mut rect, edge, r, 1., area);
                let w = rect.right - rect.left;
                let h = rect.bottom - rect.top;
                assert!((w as f64 - h as f64 * r).abs() <= 1.5);
                if edge == WMSZ_TOPRIGHT || edge == WMSZ_RIGHT {
                    assert_eq!((rect.left, rect.bottom), (18, 1062));
                }
            }
        }
        assert_eq!(fit(480., 0., 1., 1920, 1080), (480, 116));
        assert_eq!(fit(200., 16. / 9., 1.5, 1920, 1080), (480, 270));
    }
}
