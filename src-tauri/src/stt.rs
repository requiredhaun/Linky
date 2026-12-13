use crate::{binary, ffmpeg_bin, store::Store};
use anyhow::{anyhow, bail, Result};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::{path::PathBuf, time::Duration};
use tauri::{AppHandle, Emitter};
use tokio::{
    fs,
    io::AsyncWriteExt,
    process::Command,
    sync::{Mutex, Semaphore},
};
use uuid::Uuid;

static DOWNLOAD_LOCK: Mutex<()> = Mutex::const_new(());
static TRANSCRIBE_SEM: Semaphore = Semaphore::const_new(1);

#[derive(Clone, Serialize, Deserialize)]
pub struct SttCue {
    pub start: f64,
    pub end: f64,
    pub text: String,
}

fn model_spec(key: &str) -> (&'static str, &'static [&'static str]) {
    match key {
        "turbo" => (
            "ggml-large-v3-turbo-q5_0.bin",
            &[
                "https://github.com/asterzhang01/MarkX-models/releases/download/whisper-v1/ggml-large-v3-turbo-q5_0.bin",
                "https://github.com/ddddwq2q/whisper-models/releases/download/q5-models/small-q5_1.bin",
            ],
        ),
        "small-q5" => (
            "ggml-small-q5_1.bin",
            &[
                "https://github.com/ddddwq2q/whisper-models/releases/download/q5-models/small-q5_1.bin",
                "https://github.com/CapSoftware/transcription-models/releases/download/whisper-v1/ggml-small.bin",
            ],
        ),
        "small-ru" => (
            "ggml-small-ru.bin",
            &[
                "https://github.com/ddddwq2q/whisper-models/releases/download/Models/ggml-small-ru.bin",
                "https://github.com/CapSoftware/transcription-models/releases/download/whisper-v1/ggml-small.bin",
            ],
        ),
        "small" => (
            "ggml-small.bin",
            &[
                "https://github.com/CapSoftware/transcription-models/releases/download/whisper-v1/ggml-small.bin",
                "https://github.com/asterzhang01/MarkX-models/releases/download/whisper-v1/ggml-small.bin",
                "https://github.com/ddddwq2q/whisper-models/releases/download/Models/ggml-small.bin",
            ],
        ),
        "medium" => (
            "ggml-medium.bin",
            &[
                "https://github.com/ddddwq2q/whisper-models/releases/download/Models/ggml-medium.bin",
            ],
        ),
        "base" => (
            "ggml-base.bin",
            &[
                "https://github.com/CapSoftware/transcription-models/releases/download/whisper-v1/ggml-base.bin",
                "https://github.com/asterzhang01/MarkX-models/releases/download/whisper-v1/ggml-base.bin",
            ],
        ),
        "tiny" => (
            "ggml-tiny.bin",
            &[
                "https://github.com/CapSoftware/transcription-models/releases/download/whisper-v1/ggml-tiny.bin",
                "https://github.com/asterzhang01/MarkX-models/releases/download/whisper-v1/ggml-tiny.bin",
            ],
        ),
        _ => (
            "ggml-base-ru.bin",
            &[
                "https://github.com/ddddwq2q/whisper-models/releases/download/q5-models/ggml-base-ru-artyomboyko-q5_0.bin",
                "https://github.com/CapSoftware/transcription-models/releases/download/whisper-v1/ggml-small.bin",
            ],
        ),
    }
}

fn model_path(store: &Store, key: &str) -> PathBuf {
    let (file, _) = model_spec(key);
    store.data_dir().join("whisper").join(file)
}

async fn ensure_model(app: &AppHandle, store: &Store, key: &str) -> Result<PathBuf> {
    let path = model_path(store, key);
    if fs::metadata(&path)
        .await
        .map(|m| m.len() > 10_000_000)
        .unwrap_or(false)
    {
        return Ok(path);
    }

    let _guard = DOWNLOAD_LOCK.lock().await;
    if fs::metadata(&path)
        .await
        .map(|m| m.len() > 10_000_000)
        .unwrap_or(false)
    {
        return Ok(path);
    }

    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).await?;
    }

    let (_, urls) = model_spec(key);
    let client = Client::builder()
        .connect_timeout(Duration::from_secs(15))
        .read_timeout(Duration::from_secs(90))
        .user_agent("Linky/0.3")
        .build()?;

    let mut last_err = anyhow!("Не удалось скачать модель автосубтитров");
    for &url in urls {
        let _ = app.emit_to("main", "stt-progress", json!({"stage": "download", "percent": 0}));
        let res = match client.get(url).send().await {
            Ok(r) if r.status().is_success() => r,
            Ok(r) => {
                last_err = anyhow!("Сервер модели вернул {}", r.status());
                continue;
            }
            Err(e) => {
                last_err = e.into();
                continue;
            }
        };
        let total = res.content_length().unwrap_or(60_000_000);
        let tmp = path.with_extension("part");
        let mut file = fs::File::create(&tmp).await?;
        let mut res = res;
        let mut downloaded: u64 = 0;
        let mut last_pct: u8 = 0;
        let mut failed = false;
        loop {
            match res.chunk().await {
                Ok(Some(bytes)) => {
                    file.write_all(&bytes).await?;
                    downloaded += bytes.len() as u64;
                    let pct = ((downloaded.saturating_mul(100)) / total.max(1)).min(99) as u8;
                    if pct >= last_pct + 2 {
                        last_pct = pct;
                        let _ = app.emit_to(
                            "main",
                            "stt-progress",
                            json!({"stage": "download", "percent": pct}),
                        );
                    }
                }
                Ok(None) => break,
                Err(e) => {
                    last_err = e.into();
                    failed = true;
                    break;
                }
            }
        }
        file.flush().await?;
        drop(file);
        if !failed && downloaded > 10_000_000 {
            fs::rename(&tmp, &path).await?;
            let _ = app.emit_to(
                "main",
                "stt-progress",
                json!({"stage": "ready", "percent": 100}),
            );
            return Ok(path);
        }
        let _ = fs::remove_file(&tmp).await;
    }

    Err(last_err)
}

fn parse_ts(raw: &str) -> Option<f64> {
    let clean = raw.trim().replace(',', ".");
    let parts: Vec<f64> = clean.split(':').filter_map(|p| p.parse().ok()).collect();
    match parts.as_slice() {
        [h, m, s] => Some(h * 3600.0 + m * 60.0 + s),
        [m, s] => Some(m * 60.0 + s),
        _ => None,
    }
}

fn is_hallucination(text: &str) -> bool {
    let low = text.trim().to_lowercase();
    if low.is_empty() || low.len() <= 1 {
        return true;
    }
    if (low.starts_with('[') && low.ends_with(']'))
        || (low.starts_with('(') && low.ends_with(')'))
        || (low.starts_with('*') && low.ends_with('*'))
    {
        return true;
    }
    low.contains("субтитры делал")
        || low.contains("субтитры сделал")
        || low.contains("субтитры создавал")
        || low.contains("редактор субтитров")
        || low.contains("подписывайтесь на канал")
        || low == "продолжение следует..."
        || low == "музыка"
        || low == "music"
}

fn parse_vtt_offset(content: &str, offset: f64) -> Vec<SttCue> {
    let norm = content.replace('\r', "");
    let mut cues = Vec::new();
    for block in norm.split("\n\n") {
        let lines: Vec<&str> = block
            .lines()
            .map(str::trim)
            .filter(|l| !l.is_empty())
            .collect();
        let Some(pos) = lines.iter().position(|l| l.contains("-->")) else {
            continue;
        };
        let mut parts = lines[pos].split("-->");
        let (Some(a), Some(b)) = (parts.next(), parts.next()) else {
            continue;
        };
        let b_clean = b.trim().split_whitespace().next().unwrap_or("");
        let (Some(s), Some(e)) = (parse_ts(a), parse_ts(b_clean)) else {
            continue;
        };
        if e <= s {
            continue;
        }
        let text = lines[pos + 1..].join(" ").trim().to_owned();
        if is_hallucination(&text) {
            continue;
        }
        cues.push(SttCue {
            start: offset + s,
            end: offset + e,
            text,
        });
    }
    cues
}

#[tauri::command]
pub async fn stt_status(store: tauri::State<'_, Store>, model: String) -> Result<Value, String> {
    let bin = binary("whisper-cli");
    let mp = model_path(&store, &model);
    let ready = fs::metadata(&mp)
        .await
        .map(|m| m.len() > 10_000_000)
        .unwrap_or(false);
    Ok(json!({
        "binary": bin.is_file(),
        "ready": ready,
        "model": model
    }))
}

async fn extract_wav(
    ffmpeg: &PathBuf,
    stream_url: &str,
    safe_start: f64,
    safe_dur: f64,
    wav_path: &PathBuf,
    as_hls: bool,
) -> Result<(bool, String)> {
    let _ = fs::remove_file(wav_path).await;
    let start_s = format!("{safe_start:.2}");
    let dur_s = format!("{safe_dur:.2}");
    let mut cmd = Command::new(ffmpeg);
    cmd.creation_flags(0x08000000)
        .kill_on_drop(true)
        .args([
            "-loglevel",
            "error",
            "-y",
            "-reconnect",
            "1",
            "-reconnect_streamed",
            "1",
            "-reconnect_delay_max",
            "2",
        ]);
    if as_hls {
        // Local proxy serves HLS playlists and segments under extensionless UUID keys;
        // FFmpeg 8/9 rejects them unless allowed_extensions=ALL and extension_picky=0 are set.
        cmd.args([
            "-f",
            "hls",
            "-allowed_extensions",
            "ALL",
            "-extension_picky",
            "0",
            "-protocol_whitelist",
            "file,http,https,tcp,tls,crypto",
        ]);
    }
    cmd.args([
        "-ss",
        &start_s,
        "-i",
        stream_url,
        "-t",
        &dur_s,
        "-vn",
        "-ac",
        "1",
        "-ar",
        "16000",
        "-c:a",
        "pcm_s16le",
    ])
    .arg(wav_path);

    let out = tokio::time::timeout(Duration::from_secs(35), cmd.output()).await??;
    let ok = out.status.success()
        && fs::metadata(wav_path)
            .await
            .map(|m| m.len() > 2000)
            .unwrap_or(false);
    let err = if ok {
        String::new()
    } else {
        String::from_utf8_lossy(&out.stderr)
            .lines()
            .rev()
            .find(|l| !l.trim().is_empty())
            .unwrap_or("")
            .trim()
            .to_owned()
    };
    Ok((ok, err))
}

#[tauri::command]
pub async fn stt_transcribe_chunk(
    app: AppHandle,
    store: tauri::State<'_, Store>,
    stream_url: String,
    start: f64,
    duration: f64,
    lang: String,
    model: String,
    is_hls: Option<bool>,
) -> Result<Vec<SttCue>, String> {
    if !(stream_url.starts_with("http://127.0.0.1:") || stream_url.starts_with("https://")) {
        return Err("Некорректный адрес потока для автосубтитров".into());
    }
    let whisper_bin = binary("whisper-cli");
    if !whisper_bin.is_file() {
        return Err("Модуль whisper-cli.exe не найден в папке bin".into());
    }
    let ffmpeg = ffmpeg_bin(&store);
    let model_file = ensure_model(&app, &store, &model)
        .await
        .map_err(|e| e.to_string())?;

    let _permit = TRANSCRIBE_SEM
        .acquire()
        .await
        .map_err(|_| "Очередь автосубтитров закрыта".to_owned())?;

    let job = Uuid::new_v4().simple().to_string();
    let tmp_dir = std::env::temp_dir();
    let wav_path = tmp_dir.join(format!("linky-stt-{job}.wav"));
    let out_prefix = tmp_dir.join(format!("linky-stt-{job}"));
    let vtt_path = tmp_dir.join(format!("linky-stt-{job}.vtt"));

    let safe_start = start.max(0.0);
    let safe_dur = duration.clamp(6.0, 30.0);
    let prefer_hls = is_hls.unwrap_or(false) || stream_url.contains(".m3u8");

    let result: Result<Vec<SttCue>> = async {
        // 1. Extract 16 kHz mono WAV slice directly from the active stream
        //    Try the detected mode first, then automatically fall back to the alternate mode.
        let (mut extracted, mut ff_err) = extract_wav(
            &ffmpeg,
            &stream_url,
            safe_start,
            safe_dur,
            &wav_path,
            prefer_hls,
        )
        .await
        .unwrap_or_else(|e| (false, e.to_string()));

        if !extracted {
            let (ok2, err2) = extract_wav(
                &ffmpeg,
                &stream_url,
                safe_start,
                safe_dur,
                &wav_path,
                !prefer_hls,
            )
            .await
            .unwrap_or_else(|e| (false, e.to_string()));
            extracted = ok2;
            if !ok2 && !err2.is_empty() && ff_err.is_empty() {
                ff_err = err2;
            }
        }

        if !extracted {
            if ff_err.is_empty() {
                bail!("Не удалось извлечь аудио-фрагмент для субтитров");
            } else {
                let short: String = ff_err.chars().take(120).collect();
                bail!("Не удалось извлечь аудио-фрагмент: {short}");
            }
        }

        // 2. Run local whisper.cpp inference (Vulkan GPU first -> automatic CPU fallback)
        let threads = std::thread::available_parallelism()
            .map(|n| n.get().clamp(4, 12))
            .unwrap_or(6);
        let whisper_lang = if matches!(model.as_str(), "ru" | "small-ru") {
            "ru"
        } else if matches!(lang.as_str(), "ru" | "en" | "de" | "es" | "fr" | "ja" | "auto") {
            lang.as_str()
        } else {
            "auto"
        };

        let run_whisper = |force_cpu: bool| {
            let whisper_bin = whisper_bin.clone();
            let model_str = model_file.to_string_lossy().into_owned();
            let wav_str = wav_path.to_string_lossy().into_owned();
            let out_str = out_prefix.to_string_lossy().into_owned();
            let threads_str = threads.to_string();
            let lang_str = whisper_lang.to_owned();
            async move {
                let mut wh_cmd = Command::new(&whisper_bin);
                if let Some(dir) = whisper_bin.parent() {
                    wh_cmd.current_dir(dir);
                }
                wh_cmd
                    .creation_flags(0x08000000)
                    .kill_on_drop(true)
                    .args([
                        "-m",
                        &model_str,
                        "-f",
                        &wav_str,
                        "-l",
                        &lang_str,
                        "-t",
                        &threads_str,
                        "-fa",
                        "-ovtt",
                        "-of",
                        &out_str,
                        "-np",
                        "-bs",
                        "1",
                        "-bo",
                        "1",
                        "-mc",
                        "0",
                        "-et",
                        "2.4",
                        "-nth",
                        "0.65",
                        "-ml",
                        "80",
                        "-sow",
                    ]);
                if force_cpu {
                    wh_cmd.arg("-ng");
                }
                tokio::time::timeout(Duration::from_secs(60), wh_cmd.output()).await
            }
        };

        let mut wh_out = run_whisper(false).await??;
        if !wh_out.status.success() {
            wh_out = run_whisper(true).await??;
        }

        if !wh_out.status.success() {
            let err_line = String::from_utf8_lossy(&wh_out.stderr)
                .lines()
                .rev()
                .find(|l| !l.trim().is_empty())
                .unwrap_or("")
                .trim()
                .chars()
                .take(120)
                .collect::<String>();
            if err_line.is_empty() {
                bail!("Ошибка распознавания речи whisper-cli");
            }
            bail!("Ошибка whisper-cli: {err_line}");
        }

        let vtt = fs::read_to_string(&vtt_path).await.unwrap_or_default();
        Ok(parse_vtt_offset(&vtt, safe_start))
    }
    .await;

    let _ = fs::remove_file(&wav_path).await;
    let _ = fs::remove_file(&vtt_path).await;

    result.map_err(|e| e.to_string())
}
