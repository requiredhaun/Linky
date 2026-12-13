use anyhow::Result;
use flate2::read::GzDecoder;
use reqwest::Client;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::io::Read;
use std::time::Duration;

#[derive(Clone, Serialize, Deserialize)]
pub struct SubtitleHit {
    pub id: String,
    pub name: String,
    pub lang: String,
    pub format: String,
    pub url: String,
    pub downloads: u64,
}

fn cp1251_to_utf8(bytes: &[u8]) -> String {
    // Standard Windows-1251 upper table (0x80..=0xFF)
    const TABLE: [char; 128] = [
        '\u{0402}', '\u{0403}', '\u{201A}', '\u{0453}', '\u{201E}', '\u{2026}', '\u{2020}', '\u{2021}',
        '\u{20AC}', '\u{2030}', '\u{0409}', '\u{2039}', '\u{040A}', '\u{040C}', '\u{040B}', '\u{040F}',
        '\u{0452}', '\u{2018}', '\u{2019}', '\u{201C}', '\u{201D}', '\u{2022}', '\u{2013}', '\u{2014}',
        '\u{0020}', '\u{2122}', '\u{0459}', '\u{203A}', '\u{045A}', '\u{045C}', '\u{045B}', '\u{045F}',
        '\u{00A0}', '\u{040E}', '\u{045E}', '\u{0408}', '\u{00A4}', '\u{0490}', '\u{00A6}', '\u{00A7}',
        '\u{0401}', '\u{00A9}', '\u{0404}', '\u{00AB}', '\u{00AC}', '\u{00AD}', '\u{00AE}', '\u{0407}',
        '\u{00B0}', '\u{00B1}', '\u{0406}', '\u{0456}', '\u{0491}', '\u{00B5}', '\u{00B6}', '\u{00B7}',
        '\u{0451}', '\u{2116}', '\u{0454}', '\u{00BB}', '\u{0458}', '\u{0405}', '\u{0455}', '\u{0457}',
        'А', 'Б', 'В', 'Г', 'Д', 'Е', 'Ж', 'З', 'И', 'Й', 'К', 'Л', 'М', 'Н', 'О', 'П',
        'Р', 'С', 'Т', 'У', 'Ф', 'Х', 'Ц', 'Ч', 'Ш', 'Щ', 'Ъ', 'Ы', 'Ь', 'Э', 'Ю', 'Я',
        'а', 'б', 'в', 'г', 'д', 'е', 'ж', 'з', 'и', 'й', 'к', 'л', 'м', 'н', 'о', 'п',
        'р', 'с', 'т', 'у', 'ф', 'х', 'ц', 'ч', 'ш', 'щ', 'ъ', 'ы', 'ь', 'э', 'ю', 'я',
    ];
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        if b < 0x80 {
            out.push(b as char);
        } else {
            out.push(TABLE[(b - 0x80) as usize]);
        }
    }
    out
}

fn clean_query(raw: &str) -> String {
    raw.chars()
        .map(|c| {
            if c.is_alphanumeric() || c == ' ' {
                c
            } else {
                ' '
            }
        })
        .collect::<String>()
        .split_whitespace()
        .take(6)
        .collect::<Vec<_>>()
        .join(" ")
}

fn lang_to_os(lang: &str) -> &'static str {
    match lang {
        "ru" => "rus",
        "en" => "eng",
        "de" => "ger",
        "es" => "spa",
        "fr" => "fre",
        _ => "rus",
    }
}

async fn query_os(client: &Client, q: &str, os_lang: &str) -> Result<Vec<SubtitleHit>> {
    let encoded = q.replace(' ', "%20");
    let url = format!(
        "https://rest.opensubtitles.org/search/query-{encoded}/sublanguageid-{os_lang}"
    );
    let arr: Value = client
        .get(url)
        .header("User-Agent", "TemporaryUserAgent")
        .timeout(Duration::from_secs(10))
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let mut hits: Vec<SubtitleHit> = arr
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|item| {
            let fmt = item["SubFormat"].as_str().unwrap_or_default().to_lowercase();
            if fmt != "srt" && fmt != "vtt" {
                return None;
            }
            let dl = item["SubDownloadLink"].as_str()?.to_owned();
            if !dl.starts_with("https://") {
                return None;
            }
            Some(SubtitleHit {
                id: item["IDSubtitleFile"].as_str().unwrap_or_default().to_owned(),
                name: item["SubFileName"]
                    .as_str()
                    .or(item["MovieReleaseName"].as_str())
                    .unwrap_or("Субтитры")
                    .to_owned(),
                lang: item["LanguageName"]
                    .as_str()
                    .unwrap_or(os_lang)
                    .to_owned(),
                format: fmt,
                url: dl,
                downloads: item["SubDownloadsCnt"]
                    .as_str()
                    .and_then(|s| s.parse().ok())
                    .unwrap_or(0),
            })
        })
        .collect();
    hits.sort_by(|a, b| b.downloads.cmp(&a.downloads));
    hits.truncate(12);
    Ok(hits)
}

#[tauri::command]
pub async fn subtitle_search(
    client: tauri::State<'_, Client>,
    query: String,
    lang: String,
) -> Result<Vec<SubtitleHit>, String> {
    let q = clean_query(&query);
    if q.is_empty() {
        return Ok(Vec::new());
    }
    let primary = lang_to_os(&lang);
    let mut hits = query_os(&client, &q, primary).await.unwrap_or_default();
    if hits.len() < 4 && primary != "eng" {
        let extra = query_os(&client, &q, "eng").await.unwrap_or_default();
        hits.extend(extra);
        hits.truncate(12);
    }
    Ok(hits)
}

#[tauri::command]
pub async fn subtitle_download(
    client: tauri::State<'_, Client>,
    url: String,
) -> Result<String, String> {
    let parsed = reqwest::Url::parse(&url).map_err(|_| "Некорректная ссылка субтитров".to_owned())?;
    let host = parsed.host_str().unwrap_or_default();
    if parsed.scheme() != "https" || !host.ends_with("opensubtitles.org") {
        return Err("Неподдерживаемый источник субтитров".into());
    }
    let bytes = client
        .get(parsed)
        .header("User-Agent", "TemporaryUserAgent")
        .timeout(Duration::from_secs(12))
        .send()
        .await
        .map_err(|_| "Не удалось скачать субтитры".to_owned())?
        .error_for_status()
        .map_err(|_| "Файл субтитров недоступен".to_owned())?
        .bytes()
        .await
        .map_err(|_| "Ошибка чтения субтитров".to_owned())?;

    let raw: Vec<u8> = if bytes.len() >= 2 && bytes[0] == 0x1f && bytes[1] == 0x8b {
        let mut decoder = GzDecoder::new(&bytes[..]);
        let mut out = Vec::new();
        decoder
            .read_to_end(&mut out)
            .map_err(|_| "Не удалось распаковать архив субтитров".to_owned())?;
        out
    } else {
        bytes.to_vec()
    };

    let text = match String::from_utf8(raw.clone()) {
        Ok(utf) => utf,
        Err(_) => cp1251_to_utf8(&raw),
    };
    if !text.contains("-->") {
        return Err("Файл не содержит корректных таймкодов субтитров".into());
    }
    Ok(text)
}
