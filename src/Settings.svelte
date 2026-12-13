<script lang="ts">
  import { onMount } from "svelte";
  import { invoke } from "@tauri-apps/api/core";
  import {
    Play,
    Search,
    KeyRound,
    SlidersHorizontal,
    HardDrive,
    Cpu,
    Keyboard,
    Info,
    ShieldCheck,
    FileUp,
    Globe,
    Unplug,
    RotateCcw,
    Copy,
    FolderOpen,
    Download,
    Upload,
    Trash2,
    RefreshCw,
    ExternalLink,
    X,
    Check,
    FileCode2,
  } from "@lucide/svelte";
  import { limitBytes } from "./preview";
  import {
    db,
    defaults,
    ui,
    notify,
    update,
    appUpdate,
    checkAppUpdate,
    downloadAppUpdate,
    installAppUpdate,
    actions,
    sources,
    trimHistory,
    clearSearchCache,
    type CookieBrowser,
    type CookieMode,
  } from "./state.svelte";
  import { combo } from "./keys";
  import logo from "../Linky.png";

  const sections = [
    { title: "Воспроизведение", icon: Play },
    { title: "Поиск и платформы", icon: Search },
    { title: "Аккаунты и cookies", icon: KeyRound },
    { title: "Интерфейс", icon: SlidersHorizontal },
    { title: "Хранилище и данные", icon: HardDrive },
    { title: "Компоненты и обновления", icon: Cpu },
    { title: "Горячие клавиши", icon: Keyboard },
    { title: "О программе", icon: Info },
  ] as const;

  const cats = {
    sponsor: "Спонсорская интеграция",
    selfpromo: "Самореклама",
    intro: "Интро",
    outro: "Аутро",
    interaction: "Напоминание подписаться",
  };

  const browsers: { id: CookieBrowser; label: string }[] = [
    { id: "chrome", label: "Chrome" },
    { id: "edge", label: "Edge" },
    { id: "firefox", label: "Firefox" },
  ];

  const pref = $derived(db.prefs);
  const n = $derived(Math.min(Math.max(ui.section, 0), sections.length - 1));

  let size = $state(0);
  let versions = $state({
    app: "0.4.1",
    ffmpeg: "…",
    yt: "…",
    path: "",
    customFfmpeg: false,
  });
  let foundBrowsers = $state<string[]>([]);
  let busy = $state(false);
  const downloaded = $derived(appUpdate.progress);
  const percent = $derived(downloaded.total ? Math.floor(downloaded.bytes * 100 / downloaded.total) : 0);
  let importingPlatform = $state<string | null>(null);
  let confirmDialog: HTMLDialogElement;
  let licensesDialog: HTMLDialogElement;
  let lastOpener: HTMLElement | null = null;
  let navButtons: HTMLButtonElement[] = [];
  let indicatorY = $state(0);
  let indicatorH = $state(40);
  let codecSupport = $state({ h264: true, vp9: true, av1: false });

  function detectCodecs() {
    if (typeof document === "undefined") return;
    const v = document.createElement("video");
    const check = (mime: string) =>
      v.canPlayType(mime) !== "" ||
      (typeof MediaSource !== "undefined" &&
        MediaSource.isTypeSupported(mime));
    codecSupport = {
      h264: check('video/mp4; codecs="avc1.640028"'),
      vp9: check('video/webm; codecs="vp09.00.41.08"'),
      av1: check('video/mp4; codecs="av01.0.08M.08"'),
    };
  }

  async function cache(clear = false) {
    try {
      size = await invoke<number>("cache", {
        limit: clear ? 0 : limitBytes(),
      });
      if (clear) notify("Кэш превью очищен");
    } catch {
      notify("Ошибка кэша", true);
    }
  }

  async function refresh() {
    try {
      versions = await invoke("versions");
    } catch {}
  }

  function updateNavIndicator() {
    const btn = navButtons[n];
    if (!btn) return;
    indicatorY = btn.offsetTop;
    indicatorH = btn.offsetHeight;
  }

  $effect(() => {
    if (n === 4) void cache();
  });

  $effect(() => {
    // Track n to slide the active sidebar pill smoothly
    void n;
    requestAnimationFrame(updateNavIndicator);
  });

  onMount(() => {
    detectCodecs();
    void refresh();
    void invoke<string[]>("cookie_browsers")
      .then((list) => (foundBrowsers = list))
      .catch(() => {});
    requestAnimationFrame(updateNavIndicator);
  });

  function openModal(el: HTMLDialogElement) {
    lastOpener = document.activeElement as HTMLElement | null;
    if (!el.open) el.showModal();
  }

  function closeModal(el: HTMLDialogElement) {
    if (el.open) el.close();
  }

  function restoreFocus() {
    lastOpener?.focus();
    lastOpener = null;
  }

  function backdropClick(e: MouseEvent, el: HTMLDialogElement) {
    if (e.target === el) closeModal(el);
  }

  const sectionKeys: (keyof typeof defaults)[][] = [
    [
      "quality",
      "codec",
      "speed",
      "next",
      "remember",
      "keepVolume",
      "normalize",
      "skip",
      "miniAuto",
      "miniSecondPress",
      "miniCorner",
      "miniSubs",
      "miniSubPosition",
      "subs",
      "autoSubs",
      "sttModel",
      "subPosition",
      "subLang",
      "subSize",
      "sponsor",
      "mode",
      "sponsorTypes",
    ],
    ["enabled", "mix", "first", "limit", "region", "lang", "safe", "record", "suggest"],
    [
      "ytCookieMode",
      "ytCookieBrowser",
      "ytCookieFile",
      "vkCookieMode",
      "vkCookieBrowser",
      "vkCookieFile",
    ],
    ["zoom", "glow", "dots", "eco", "motion", "newTab", "restore", "closeLast", "dense", "uiLang"],
    ["days", "cacheSize"],
    ["auto", "autoAppUpdate", "channel", "ffmpegPath"],
    ["keys"],
    [],
  ];

  async function resetSection() {
    const values = structuredClone(defaults);
    for (const k of sectionKeys[n]) {
      Object.assign(pref, { [k]: values[k] });
    }
    if (n === 2) {
      await Promise.all([
        invoke("cookie_clear", { platform: "YouTube" }).catch(() => {}),
        invoke("cookie_clear", { platform: "VK Видео" }).catch(() => {}),
      ]);
      clearSearchCache();
    }
    if (n === 5) void refresh();
    notify("Настройки раздела сброшены");
  }

  function rebind(e: KeyboardEvent, i: number) {
    e.preventDefault();
    e.stopPropagation();
    if (["Control", "Alt", "Shift", "Meta"].includes(e.key)) return;
    const value = combo(e);
    const old = pref.keys.indexOf(value);
    if (value === "Shift+Alt+O") {
      notify("Сочетание занято глобальным мини-плеером");
      return;
    }
    if (old !== -1 && old !== i) {
      notify("Конфликт: уже назначено для «" + actions[old] + "»");
      return;
    }
    pref.keys[i] = value;
  }

  async function importCookieFile(platform: "YouTube" | "VK Видео") {
    importingPlatform = platform;
    try {
      const fileName = await invoke<string | null>("cookie_import", {
        platform,
      });
      if (!fileName) return;
      if (platform === "YouTube") {
        pref.ytCookieMode = "file";
        pref.ytCookieFile = fileName;
      } else {
        pref.vkCookieMode = "file";
        pref.vkCookieFile = fileName;
      }
      clearSearchCache();
      notify(`Cookies для ${platform} подключены`);
    } catch (e) {
      notify(String(e) || "Не удалось импортировать cookies.txt", true);
    } finally {
      importingPlatform = null;
    }
  }

  function setBrowserMode(
    platform: "YouTube" | "VK Видео",
    browser: CookieBrowser,
  ) {
    if (platform === "YouTube") {
      pref.ytCookieMode = "browser";
      pref.ytCookieBrowser = browser;
    } else {
      pref.vkCookieMode = "browser";
      pref.vkCookieBrowser = browser;
    }
    clearSearchCache();
    const label = browsers.find((b) => b.id === browser)?.label ?? browser;
    notify(`${platform}: чтение cookies из ${label}`);
  }

  async function disconnectCookies(platform: "YouTube" | "VK Видео") {
    try {
      await invoke("cookie_clear", { platform });
    } catch {}
    if (platform === "YouTube") {
      pref.ytCookieMode = "none";
      pref.ytCookieFile = "";
    } else {
      pref.vkCookieMode = "none";
      pref.vkCookieFile = "";
    }
    clearSearchCache();
    notify(`Cookies для ${platform} отключены`);
  }

  async function openVkLogin() {
    try {
      await invoke("vk_login");
      notify("Открыто окно входа VK Видео");
    } catch {
      notify("Не удалось открыть окно входа VK", true);
    }
  }

  async function chooseFfmpeg() {
    try {
      const picked = await invoke<string | null>("pick_ffmpeg");
      if (!picked) return;
      pref.ffmpegPath = picked;
      await refresh();
      notify("Указан пользовательский ffmpeg");
    } catch (e) {
      notify(String(e) || "Не удалось выбрать ffmpeg", true);
    }
  }

  async function resetFfmpeg() {
    pref.ffmpegPath = "";
    await refresh();
    notify("Используется встроенный ffmpeg");
  }

  async function file(action: string) {
    try {
      const safePrefs = {
        ...$state.snapshot(pref),
        ytCookieMode: "none",
        ytCookieFile: "",
        vkCookieMode: "none",
        vkCookieFile: "",
      };
      const data = await invoke<any>("file_action", {
        action,
        data:
          action === "export"
            ? {
                lists: db.lists,
                likes: db.likes,
                channels: db.channels,
                prefs: safePrefs,
              }
            : null,
      });
      if (!data) return;
      if (action === "move") ui.path = data.path;
      if (action === "import") {
        const valid = (v: any) =>
          v &&
          typeof v.id === "string" &&
          typeof v.title === "string" &&
          sources.includes(v.platform) &&
          typeof v.thumbnail === "string" &&
          (!v.thumbnail || v.thumbnail.startsWith("https://"));
        const items = (arr: any) =>
          Array.isArray(arr) &&
          arr.every(valid) &&
          new Set(arr.map((v) => v.platform + v.id)).size === arr.length;
        if (
          !Array.isArray(data.lists) ||
          !data.lists.every(
            (l: any) =>
              l &&
              typeof l.title === "string" &&
              typeof l.id === "string" &&
              items(l.items),
          ) ||
          !items(data.likes)
        )
          throw Error();
        const settings = structuredClone(defaults);
        const privateKeys = new Set([
          "ytCookieMode",
          "ytCookieFile",
          "vkCookieMode",
          "vkCookieFile",
        ]);
        for (const [k, defaultValue] of Object.entries(defaults)) {
          if (privateKeys.has(k)) continue;
          const value = data.prefs?.[k];
          if (typeof value !== typeof defaultValue) continue;
          if (
            Array.isArray(defaultValue) &&
            (!Array.isArray(value) ||
              !value.every((i) => typeof i === "string"))
          )
            throw Error();
          Object.assign(settings, { [k]: value });
        }
        // Keep current local cookies active on import
        settings.ytCookieMode = pref.ytCookieMode;
        settings.ytCookieFile = pref.ytCookieFile;
        settings.ytCookieBrowser = pref.ytCookieBrowser;
        settings.vkCookieMode = pref.vkCookieMode;
        settings.vkCookieFile = pref.vkCookieFile;
        settings.vkCookieBrowser = pref.vkCookieBrowser;

        if (
          !settings.enabled.length ||
          !settings.enabled.every((s) => sources.includes(s)) ||
          settings.volume < 0 ||
          settings.volume > 1 ||
          settings.keys.length !== actions.length
        )
          throw Error();
        db.prefs = settings;
        db.lists = data.lists;
        db.likes = data.likes;
        if (Array.isArray(data.channels)) {
          db.channels = data.channels.filter(
            (c: any) =>
              c &&
              typeof c.name === "string" &&
              typeof c.id === "string" &&
              sources.includes(c.platform),
          );
        }
      }
      notify("Готово");
    } catch {
      notify("Операция не выполнена. Проверьте файл и права на папку.", true);
    }
  }

  async function wipe() {
    await Promise.all([
      invoke("cookie_clear", { platform: "YouTube" }).catch(() => {}),
      invoke("cookie_clear", { platform: "VK Видео" }).catch(() => {}),
    ]);
    db.prefs = structuredClone(defaults);
    db.queries = [];
    db.lists = [];
    db.likes = [];
    db.channels = [];
    db.history = [];
    db.tabs = db.tabs.filter((t) => t.id === db.active);
    db.tabs[0].pages = [{ kind: "Настройки" }];
    db.tabs[0].index = 0;
    clearSearchCache();
    closeModal(confirmDialog);
    notify("Все данные сброшены");
  }

  function browserLabel(b: CookieBrowser) {
    return browsers.find((item) => item.id === b)?.label ?? b;
  }

  function cookieStatusText(
    mode: CookieMode,
    fileName: string,
    browser: CookieBrowser,
  ) {
    if (mode === "file")
      return `Подключено · ${fileName || "cookies.txt"}`;
    if (mode === "browser")
      return `Подключено · ${browserLabel(browser)}`;
    return "Не подключено";
  }

  function copyDiagnostics() {
    const info = [
      `Linky ${versions.app}`,
      `OS: Windows x64 (WebView2)`,
      `Codecs: H.264=${codecSupport.h264 ? "yes" : "no"}, VP9=${codecSupport.vp9 ? "yes" : "no"}, AV1=${codecSupport.av1 ? "yes" : "no"}`,
      `yt-dlp: ${versions.yt} (${pref.channel})`,
      `ffmpeg: ${versions.ffmpeg}`,
      `ffmpeg path: ${versions.path}`,
      `data path: ${ui.path}`,
    ].join("\n");
    void navigator.clipboard.writeText(info).then(() => {
      notify("Диагностическая информация скопирована");
    });
  }
</script>

<div class="settings-head">
  <span class="eyebrow">КОНФИГУРАЦИЯ</span>
  <h1>Настрой<em>ки</em></h1>
</div>

<div class="settings">
  <nav aria-label="Разделы настроек">
    <span
      class="nav-pill"
      aria-hidden="true"
      style:transform={`translateY(${indicatorY}px)`}
      style:height={`${indicatorH}px`}
    ></span>
    {#each sections as item, i}
      <button
        bind:this={navButtons[i]}
        class:active={n === i}
        onclick={() => (ui.section = i)}
      >
        <item.icon size={17} />
        <span>{item.title}</span>
        {#if i === 2 && (pref.ytCookieMode !== "none" || pref.vkCookieMode !== "none")}
          <i class="status-dot on" title="Подключено"></i>
        {/if}
      </button>
    {/each}
  </nav>

  <div class="panel">
    {#key n}
      <div class="section-body">
        <div class="section-header">
          <h2>{sections[n].title}</h2>
          {#if n < 7}
            <button class="ghost" onclick={resetSection}>
              <RotateCcw size={15} />
              Сбросить раздел
            </button>
          {/if}
        </div>

        {#if n === 0}
          <!-- 1. Воспроизведение -->
          <div class="group-title">Видео и звук</div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Качество по умолчанию</span>
              <span class="setting-desc"
                >Если выбранного качества нет, используется ближайшее ниже</span
              >
            </div>
            <select bind:value={pref.quality}>
              {#each ["Авто", "2160p", "1440p", "1080p", "720p", "480p", "360p"] as q}
                <option value={q}>{q}</option>
              {/each}
            </select>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Предпочитаемый кодек</span>
              <span class="setting-desc">
                Поддержка WebView2:
                <span class="codec-badge" class:ok={codecSupport.h264}
                  >H.264 {codecSupport.h264 ? "✓" : "—"}</span
                >
                <span class="codec-badge" class:ok={codecSupport.vp9}
                  >VP9 {codecSupport.vp9 ? "✓" : "—"}</span
                >
                <span class="codec-badge" class:ok={codecSupport.av1}
                  >AV1 {codecSupport.av1 ? "✓" : "—"}</span
                >
              </span>
            </div>
            <div class="segmented" role="radiogroup" aria-label="Кодек">
              {#each ["Авто", "H.264", "VP9", "AV1"] as c}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.codec === c}
                  class:selected={pref.codec === c}
                  onclick={() => (pref.codec = c)}>{c}</button
                >
              {/each}
            </div>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Скорость по умолчанию</span>
              <span class="setting-desc">От 0.5× до 2.0× с шагом 0.25×</span>
            </div>
            <div class="slider-control">
              <input
                type="range"
                min="0.5"
                max="2"
                step="0.25"
                value={pref.speed}
                style:--pct={`${((pref.speed - 0.5) / 1.5) * 100}%`}
                oninput={(e) => (pref.speed = Number(e.currentTarget.value))}
              />
              <span class="slider-value">{pref.speed.toFixed(2).replace(/\.00$/, "")}×</span>
            </div>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Шаг перемотки стрелками</span>
              <span class="setting-desc">Интервал в секундах для ← и →</span>
            </div>
            <div class="segmented" role="radiogroup" aria-label="Шаг перемотки">
              {#each [5, 10, 15, 30] as s}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.skip === s}
                  class:selected={pref.skip === s}
                  onclick={() => (pref.skip = s)}>{s} с</button
                >
              {/each}
            </div>
          </div>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Автовоспроизведение следующего видео</span>
              <span class="setting-desc"
                >Переходить к следующему ролику в плейлисте автоматически</span
              >
            </span>
            <input type="checkbox" class="switch" bind:checked={pref.next} />
          </label>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Запоминать позицию воспроизведения</span>
              <span class="setting-desc"
                >Продолжать просмотр с того же места при повторном открытии</span
              >
            </span>
            <input
              type="checkbox"
              class="switch"
              bind:checked={pref.remember}
            />
          </label>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Запоминать громкость между запусками</span>
            </span>
            <input
              type="checkbox"
              class="switch"
              bind:checked={pref.keepVolume}
            />
          </label>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Нормализация громкости</span>
              <span class="setting-desc"
                >Выравнивание резких перепадов через динамический компрессор</span
              >
            </span>
            <input
              type="checkbox"
              class="switch"
              bind:checked={pref.normalize}
            />
          </label>

          <div class="group-title">Субтитры</div>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Включать субтитры по умолчанию</span>
            </span>
            <input type="checkbox" class="switch" bind:checked={pref.subs} />
          </label>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Автогенерация субтитров из речи (Whisper AI)</span>
              <span class="setting-desc"
                >Локально распознаёт голос, если у видео нет встроенных субтитров</span
              >
            </span>
            <input
              type="checkbox"
              class="switch"
              bind:checked={pref.autoSubs}
            />
          </label>

          {#if pref.autoSubs}
            <div class="setting-row">
              <div class="setting-info">
                <span class="setting-label">Модель автосубтитров</span>
                <span class="setting-desc"
                  >Скачивается один раз, ускоряется на GPU (Vulkan) с откатом на CPU</span
                >
              </div>
              <div class="segmented" role="radiogroup">
                {#each [
                  ["turbo", "Large Turbo (547 МБ · топ)"],
                  ["small-q5", "Small Q5 (181 МБ · быстрая)"],
                  ["small-ru", "Small RU (465 МБ)"],
                  ["ru", "Base RU (57 МБ)"],
                ] as [id, lbl]}
                  <button
                    type="button"
                    role="radio"
                    aria-checked={pref.sttModel === id}
                    class:selected={pref.sttModel === id}
                    onclick={() => (pref.sttModel = id)}>{lbl}</button
                  >
                {/each}
              </div>
            </div>
          {/if}

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Язык субтитров</span>
            </div>
            <select bind:value={pref.subLang}>
              <option value="ru">Русский (ru)</option>
              <option value="en">English (en)</option>
              <option value="de">Deutsch (de)</option>
              <option value="es">Español (es)</option>
              <option value="fr">Français (fr)</option>
            </select>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Размер субтитров</span>
            </div>
            <div class="slider-control">
              <input
                type="range"
                min="16"
                max="32"
                step="2"
                value={pref.subSize}
                style:--pct={`${((pref.subSize - 16) / 16) * 100}%`}
                oninput={(e) => (pref.subSize = Number(e.currentTarget.value))}
              />
              <span class="slider-value">{pref.subSize} px</span>
            </div>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Расположение субтитров на видео</span>
            </div>
            <div class="segmented" role="radiogroup">
              {#each ["Снизу", "Сверху"] as pos}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.subPosition === pos}
                  class:selected={pref.subPosition === pos}
                  onclick={() => (pref.subPosition = pos)}>{pos}</button
                >
              {/each}
            </div>
          </div>

          <div class="group-title">SponsorBlock (YouTube)</div>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Включить SponsorBlock</span>
              <span class="setting-desc"
                >Пропуск рекламных интеграций и неинформативных сегментов</span
              >
            </span>
            <input
              type="checkbox"
              class="switch"
              bind:checked={pref.sponsor}
            />
          </label>

          {#if pref.sponsor}
            <div class="setting-row">
              <div class="setting-info">
                <span class="setting-label">Режим пропуска</span>
              </div>
              <div class="segmented" role="radiogroup">
                {#each ["Пропускать", "Спрашивать"] as m}
                  <button
                    type="button"
                    role="radio"
                    aria-checked={pref.mode === m}
                    class:selected={pref.mode === m}
                    onclick={() => (pref.mode = m)}
                    >{m === "Пропускать" ? "Автоматически" : "Спрашивать"}</button
                  >
                {/each}
              </div>
            </div>

            <div class="sub-group">
              {#each Object.entries(cats) as [id, text]}
                <label class="setting-row compact">
                  <span class="setting-label">{text}</span>
                  <input
                    type="checkbox"
                    class="switch"
                    value={id}
                    bind:group={db.prefs.sponsorTypes}
                  />
                </label>
              {/each}
            </div>
          {/if}

          <div class="group-title">Мини-плеер</div>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Открывать при сворачивании окна</span>
              <span class="setting-desc"
                >Также переключается глобальным сочетанием Alt+Shift+O</span
              >
            </span>
            <input
              type="checkbox"
              class="switch"
              bind:checked={pref.miniAuto}
            />
          </label>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Повторное нажатие Alt+Shift+O</span>
              <span class="setting-desc"
                >Скрыть мини-плеер (с паузой видео) или развернуть окно Linky</span
              >
            </div>
            <div class="segmented" role="radiogroup">
              {#each ["Скрыть мини-плеер", "Открыть окно Linky"] as act}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.miniSecondPress === act}
                  class:selected={pref.miniSecondPress === act}
                  onclick={() => (pref.miniSecondPress = act)}>{act}</button
                >
              {/each}
            </div>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Расположение на экране</span>
            </div>
            <select bind:value={pref.miniCorner}>
              {#each ["Слева снизу", "Справа снизу", "Слева сверху", "Справа сверху"] as corner}
                <option value={corner}>{corner}</option>
              {/each}
            </select>
          </div>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Субтитры в мини-плеере</span>
            </span>
            <input
              type="checkbox"
              class="switch"
              bind:checked={pref.miniSubs}
            />
          </label>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Текст мини-плеера</span>
            </div>
            <div class="segmented" role="radiogroup">
              {#each ["Снизу", "Сверху"] as pos}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.miniSubPosition === pos}
                  class:selected={pref.miniSubPosition === pos}
                  onclick={() => (pref.miniSubPosition = pos)}>{pos}</button
                >
              {/each}
            </div>
          </div>
        {:else if n === 1}
          <!-- 2. Поиск и платформы -->
          <div class="group-title">Включённые источники</div>
          {#each sources as s}
            <label class="setting-row">
              <span class="setting-info">
                <span class="setting-label">{s}</span>
              </span>
              <input
                type="checkbox"
                class="switch"
                checked={pref.enabled.includes(s)}
                disabled={pref.enabled.length === 1 && pref.enabled[0] === s}
                onchange={(e) => {
                  pref.enabled = e.currentTarget.checked
                    ? [...pref.enabled, s]
                    : pref.enabled.filter((i) => i !== s);
                }}
              />
            </label>
          {/each}

          <div class="group-title">Выдача и фильтры</div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Порядок смешивания результатов</span>
            </div>
            <div class="segmented" role="radiogroup">
              {#each ["По релевантности", "Чередовать", "Сначала выбранная"] as m}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.mix === m}
                  class:selected={pref.mix === m}
                  onclick={() => (pref.mix = m)}>{m}</button
                >
              {/each}
            </div>
          </div>

          {#if pref.mix === "Сначала выбранная"}
            <div class="setting-row">
              <div class="setting-info">
                <span class="setting-label">Приоритетная платформа</span>
              </div>
              <select bind:value={pref.first}>
                {#each sources as s}
                  <option value={s}>{s}</option>
                {/each}
              </select>
            </div>
          {/if}

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Результатов на платформу</span>
            </div>
            <div class="segmented" role="radiogroup">
              {#each [10, 20, 30] as lim}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.limit === lim}
                  class:selected={pref.limit === lim}
                  onclick={() => (pref.limit = lim)}>{lim}</button
                >
              {/each}
            </div>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Регион поиска</span>
            </div>
            <select bind:value={pref.region}>
              <option value="RU">Россия (RU)</option>
              <option value="BY">Беларусь (BY)</option>
              <option value="KZ">Казахстан (KZ)</option>
            </select>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Язык поиска</span>
            </div>
            <select bind:value={pref.lang}>
              <option value="ru">Русский (ru)</option>
              <option value="en">English (en)</option>
            </select>
          </div>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Безопасный поиск</span>
              <span class="setting-desc"
                >Скрывать материалы с возрастными ограничениями в выдаче</span
              >
            </span>
            <input
              type="checkbox"
              class="switch"
              bind:checked={pref.safe}
              onchange={() => clearSearchCache()}
            />
          </label>

          <div class="group-title">История и подсказки</div>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Сохранять историю поиска</span>
            </span>
            <input type="checkbox" class="switch" bind:checked={pref.record} />
          </label>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Подсказки при вводе</span>
              <span class="setting-desc"
                >Показывать недавние запросы под строкой поиска</span
              >
            </span>
            <input
              type="checkbox"
              class="switch"
              bind:checked={pref.suggest}
            />
          </label>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Очистить историю поиска</span>
              <span class="setting-desc"
                >Сохранено запросов: {db.queries.length}</span
              >
            </div>
            <button
              disabled={!db.queries.length}
              onclick={() => {
                db.queries = [];
                notify("История поиска очищена");
              }}
            >
              <Trash2 size={15} />
              Очистить
            </button>
          </div>
        {:else if n === 2}
          <!-- 3. Аккаунты и cookies -->
          <div class="callout">
            <ShieldCheck size={20} />
            <div>
              <strong>Зачем подключать cookies?</strong>
              <p>
                Позволяет открывать видео с возрастными ограничениями, закрытые
                ролики по ссылке и снижает количество проверок со стороны
                платформ. Cookies хранятся исключительно локально на этом
                устройстве и никогда не записываются в логи.
              </p>
            </div>
          </div>

          <!-- YouTube -->
          <div class="account-block">
            <div class="account-head">
              <div>
                <h3>YouTube</h3>
                <div
                  class="status-pill"
                  class:connected={pref.ytCookieMode !== "none"}
                >
                  <i
                    class="status-dot"
                    class:on={pref.ytCookieMode !== "none"}
                  ></i>
                  {cookieStatusText(
                    pref.ytCookieMode,
                    pref.ytCookieFile,
                    pref.ytCookieBrowser,
                  )}
                </div>
              </div>
              {#if pref.ytCookieMode !== "none"}
                <button
                  class="danger-ghost"
                  onclick={() => disconnectCookies("YouTube")}
                >
                  <Unplug size={15} />
                  Отключить
                </button>
              {/if}
            </div>

            <div class="account-controls">
              <div class="setting-row compact">
                <span class="setting-label">Способ подключения</span>
                <div class="segmented" role="radiogroup" aria-label="Способ YouTube">
                  <button
                    type="button"
                    role="radio"
                    aria-checked={pref.ytCookieMode === "file"}
                    class:selected={pref.ytCookieMode === "file"}
                    onclick={() => importCookieFile("YouTube")}
                    disabled={importingPlatform === "YouTube"}
                  >
                    <FileUp size={14} />
                    cookies.txt
                  </button>
                  <button
                    type="button"
                    role="radio"
                    aria-checked={pref.ytCookieMode === "browser"}
                    class:selected={pref.ytCookieMode === "browser"}
                    onclick={() =>
                      setBrowserMode("YouTube", pref.ytCookieBrowser)}
                  >
                    <Globe size={14} />
                    Из браузера
                  </button>
                </div>
              </div>

              {#if pref.ytCookieMode === "file"}
                <div class="setting-row compact">
                  <div class="setting-info">
                    <span class="setting-label">Файл Netscape cookies.txt</span>
                    <span class="setting-desc"
                      >{pref.ytCookieFile || "Локальная копия подключена"}</span
                    >
                  </div>
                  <button
                    class:loading={importingPlatform === "YouTube"}
                    disabled={importingPlatform === "YouTube"}
                    onclick={() => importCookieFile("YouTube")}
                  >
                    <span class="btn-label">Заменить файл</span>
                  </button>
                </div>
              {:else if pref.ytCookieMode === "browser"}
                <div class="setting-row compact">
                  <div class="setting-info">
                    <span class="setting-label">Установленный браузер</span>
                    <span class="setting-desc"
                      >При ошибке блокировки в Chrome/Edge закройте браузер или
                      используйте cookies.txt</span
                    >
                  </div>
                  <div class="segmented" role="radiogroup" aria-label="Браузер YouTube">
                    {#each browsers as b}
                      <button
                        type="button"
                        role="radio"
                        aria-checked={pref.ytCookieBrowser === b.id}
                        class:selected={pref.ytCookieBrowser === b.id}
                        onclick={() => setBrowserMode("YouTube", b.id)}
                      >
                        {b.label}
                        {#if foundBrowsers.includes(b.id)}
                          <Check size={12} />
                        {/if}
                      </button>
                    {/each}
                  </div>
                </div>
              {:else}
                <div class="account-actions">
                  <button
                    class="primary"
                    class:loading={importingPlatform === "YouTube"}
                    disabled={importingPlatform === "YouTube"}
                    onclick={() => importCookieFile("YouTube")}
                  >
                    <span class="btn-label">
                      <FileUp size={15} />
                      Импортировать cookies.txt
                    </span>
                  </button>
                  <button
                    onclick={() =>
                      setBrowserMode(
                        "YouTube",
                        (foundBrowsers[0] as CookieBrowser) || "chrome",
                      )}
                  >
                    <Globe size={15} />
                    Читать из браузера
                  </button>
                </div>
              {/if}
            </div>
          </div>

          <!-- VK Видео -->
          <div class="account-block">
            <div class="account-head">
              <div>
                <h3>VK Видео</h3>
                <div
                  class="status-pill"
                  class:connected={pref.vkCookieMode !== "none"}
                >
                  <i
                    class="status-dot"
                    class:on={pref.vkCookieMode !== "none"}
                  ></i>
                  {cookieStatusText(
                    pref.vkCookieMode,
                    pref.vkCookieFile,
                    pref.vkCookieBrowser,
                  )}
                </div>
              </div>
              <div class="row">
                <button onclick={openVkLogin}>
                  <ExternalLink size={15} />
                  Войти в окне VK
                </button>
                {#if pref.vkCookieMode !== "none"}
                  <button
                    class="danger-ghost"
                    onclick={() => disconnectCookies("VK Видео")}
                  >
                    <Unplug size={15} />
                    Отключить
                  </button>
                {/if}
              </div>
            </div>

            <div class="account-controls">
              <div class="setting-row compact">
                <span class="setting-label">Способ подключения cookies</span>
                <div class="segmented" role="radiogroup" aria-label="Способ VK">
                  <button
                    type="button"
                    role="radio"
                    aria-checked={pref.vkCookieMode === "file"}
                    class:selected={pref.vkCookieMode === "file"}
                    onclick={() => importCookieFile("VK Видео")}
                    disabled={importingPlatform === "VK Видео"}
                  >
                    <FileUp size={14} />
                    cookies.txt
                  </button>
                  <button
                    type="button"
                    role="radio"
                    aria-checked={pref.vkCookieMode === "browser"}
                    class:selected={pref.vkCookieMode === "browser"}
                    onclick={() =>
                      setBrowserMode("VK Видео", pref.vkCookieBrowser)}
                  >
                    <Globe size={14} />
                    Из браузера
                  </button>
                </div>
              </div>

              {#if pref.vkCookieMode === "file"}
                <div class="setting-row compact">
                  <div class="setting-info">
                    <span class="setting-label">Файл Netscape cookies.txt</span>
                    <span class="setting-desc"
                      >{pref.vkCookieFile || "Локальная копия подключена"}</span
                    >
                  </div>
                  <button
                    class:loading={importingPlatform === "VK Видео"}
                    disabled={importingPlatform === "VK Видео"}
                    onclick={() => importCookieFile("VK Видео")}
                  >
                    <span class="btn-label">Заменить файл</span>
                  </button>
                </div>
              {:else if pref.vkCookieMode === "browser"}
                <div class="setting-row compact">
                  <div class="setting-info">
                    <span class="setting-label">Установленный браузер</span>
                    <span class="setting-desc"
                      >Используется для загрузки метаданных и закрытых видео VK</span
                    >
                  </div>
                  <div class="segmented" role="radiogroup" aria-label="Браузер VK">
                    {#each browsers as b}
                      <button
                        type="button"
                        role="radio"
                        aria-checked={pref.vkCookieBrowser === b.id}
                        class:selected={pref.vkCookieBrowser === b.id}
                        onclick={() => setBrowserMode("VK Видео", b.id)}
                      >
                        {b.label}
                        {#if foundBrowsers.includes(b.id)}
                          <Check size={12} />
                        {/if}
                      </button>
                    {/each}
                  </div>
                </div>
              {:else}
                <div class="account-actions">
                  <button
                    class="primary"
                    class:loading={importingPlatform === "VK Видео"}
                    disabled={importingPlatform === "VK Видео"}
                    onclick={() => importCookieFile("VK Видео")}
                  >
                    <span class="btn-label">
                      <FileUp size={15} />
                      Импортировать cookies.txt
                    </span>
                  </button>
                  <button
                    onclick={() =>
                      setBrowserMode(
                        "VK Видео",
                        (foundBrowsers[0] as CookieBrowser) || "chrome",
                      )}
                  >
                    <Globe size={15} />
                    Читать из браузера
                  </button>
                </div>
              {/if}
            </div>
          </div>
        {:else if n === 3}
          <!-- 4. Интерфейс -->
          <div class="group-title">Внешний вид и эффекты</div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Масштаб интерфейса</span>
            </div>
            <div class="segmented" role="radiogroup">
              {#each [90, 100, 110, 125] as z}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.zoom === z}
                  class:selected={pref.zoom === z}
                  onclick={() => (pref.zoom = z)}>{z}%</button
                >
              {/each}
            </div>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Плотность карточек</span>
            </div>
            <div class="segmented" role="radiogroup">
              <button
                type="button"
                role="radio"
                aria-checked={!pref.dense}
                class:selected={!pref.dense}
                onclick={() => (pref.dense = false)}>Обычная</button
              >
              <button
                type="button"
                role="radio"
                aria-checked={pref.dense}
                class:selected={pref.dense}
                onclick={() => (pref.dense = true)}>Компактная</button
              >
            </div>
          </div>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Ambient-свечение</span>
              <span class="setting-desc"
                >Мягкое рассеянное фоновое освещение с оттенком раздела</span
              >
            </span>
            <input type="checkbox" class="switch" bind:checked={pref.glow} />
          </label>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Halftone-анимация</span>
              <span class="setting-desc"
                >Живое движение точечной графики на главном экране</span
              >
            </span>
            <input type="checkbox" class="switch" bind:checked={pref.dots} />
          </label>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Режим «Экономия ресурсов»</span>
              <span class="setting-desc"
                >Отключает фоновые анимации, свечение и визуальные эффекты</span
              >
            </span>
            <input type="checkbox" class="switch" bind:checked={pref.eco} />
          </label>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Уменьшение движения</span>
              <span class="setting-desc"
                >Убирает перемещения и масштаб, оставляя короткий fade</span
              >
            </div>
            <div class="segmented" role="radiogroup">
              {#each ["Системное", "Всегда", "Выключено"] as m}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.motion === m}
                  class:selected={pref.motion === m}
                  onclick={() => (pref.motion = m)}>{m}</button
                >
              {/each}
            </div>
          </div>

          <div class="group-title">Вкладки и язык</div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Открытие видео</span>
            </div>
            <div class="segmented" role="radiogroup">
              <button
                type="button"
                role="radio"
                aria-checked={!pref.newTab}
                class:selected={!pref.newTab}
                onclick={() => (pref.newTab = false)}>В текущей вкладке</button
              >
              <button
                type="button"
                role="radio"
                aria-checked={pref.newTab}
                class:selected={pref.newTab}
                onclick={() => (pref.newTab = true)}>В новой вкладке</button
              >
            </div>
          </div>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Восстанавливать вкладки при запуске</span>
            </span>
            <input type="checkbox" class="switch" bind:checked={pref.restore} />
          </label>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Закрытие последней вкладки</span>
            </div>
            <div class="segmented" role="radiogroup">
              <button
                type="button"
                role="radio"
                aria-checked={!pref.closeLast}
                class:selected={!pref.closeLast}
                onclick={() => (pref.closeLast = false)}>Открыть главную</button
              >
              <button
                type="button"
                role="radio"
                aria-checked={pref.closeLast}
                class:selected={pref.closeLast}
                onclick={() => (pref.closeLast = true)}>Закрыть окно</button
              >
            </div>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Язык интерфейса</span>
              <span class="setting-desc">Пока доступен только русский</span>
            </div>
            <select bind:value={pref.uiLang}>
              <option value="ru">Русский</option>
            </select>
          </div>
        {:else if n === 4}
          <!-- 5. Хранилище и данные -->
          <div class="group-title">Папка данных и кэш</div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Локальная база SQLite</span>
              <span class="setting-desc mono">{ui.path}</span>
            </div>
            <button onclick={() => file("move")}>
              <FolderOpen size={15} />
              Изменить
            </button>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Кэш превью и метаданных</span>
              <span class="setting-desc"
                >Занято на диске: {(size / 1048576).toFixed(1)} МБ</span
              >
            </div>
            <button onclick={() => cache(true)}>
              <Trash2 size={15} />
              Очистить кэш
            </button>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Лимит размера кэша</span>
            </div>
            <div class="segmented" role="radiogroup">
              {#each [250, 500, 1024, 0] as lim}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.cacheSize === lim}
                  class:selected={pref.cacheSize === lim}
                  onclick={() => (pref.cacheSize = lim)}
                  >{lim === 0
                    ? "Без лимита"
                    : lim === 1024
                      ? "1 ГБ"
                      : lim + " МБ"}</button
                >
              {/each}
            </div>
          </div>

          <div class="group-title">История и резервные копии</div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Хранить историю просмотра</span>
              <span class="setting-desc"
                >Записей в истории: {db.history.length}</span
              >
            </div>
            <div class="row">
              <select
                value={pref.days}
                onchange={(e) => {
                  pref.days = Number(e.currentTarget.value);
                  trimHistory();
                }}
              >
                <option value={0}>Всегда</option>
                <option value={7}>7 дней</option>
                <option value={30}>30 дней</option>
                <option value={90}>90 дней</option>
                <option value={365}>365 дней</option>
              </select>
              <button
                disabled={!db.history.length}
                onclick={() => {
                  db.history = [];
                  notify("История просмотра очищена");
                }}>Очистить историю</button
              >
            </div>
          </div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Экспорт и импорт (JSON)</span>
              <span class="setting-desc"
                >Плейлисты, понравившиеся и настройки (без cookies)</span
              >
            </div>
            <div class="row">
              <button onclick={() => file("export")}>
                <Download size={15} />
                Экспорт
              </button>
              <button onclick={() => file("import")}>
                <Upload size={15} />
                Импорт
              </button>
            </div>
          </div>

          <div class="setting-row danger-row">
            <div class="setting-info">
              <span class="setting-label">Полный сброс Linky</span>
              <span class="setting-desc"
                >Удалит все плейлисты, историю, cookies и сбросит настройки</span
              >
            </div>
            <button
              class="danger-ghost"
              onclick={() => openModal(confirmDialog)}
            >
              <Trash2 size={15} />
              Сбросить всё
            </button>
          </div>
        {:else if n === 5}
          <!-- 6. Компоненты и обновления -->
          <div class="group-title">yt-dlp</div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Текущая версия yt-dlp</span>
              <span class="setting-desc mono">{versions.yt}</span>
            </div>
            <button
              class="primary"
              class:loading={busy}
              disabled={busy}
              onclick={async () => {
                busy = true;
                await update();
                await refresh();
                busy = false;
              }}
            >
              <span class="btn-label">
                <RefreshCw size={15} />
                Проверить обновление
              </span>
            </button>
          </div>

          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Обновлять yt-dlp при запуске</span>
            </span>
            <input type="checkbox" class="switch" bind:checked={pref.auto} />
          </label>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Канал обновлений</span>
            </div>
            <div class="segmented" role="radiogroup">
              {#each ["stable", "nightly"] as ch}
                <button
                  type="button"
                  role="radio"
                  aria-checked={pref.channel === ch}
                  class:selected={pref.channel === ch}
                  onclick={() => (pref.channel = ch)}>{ch}</button
                >
              {/each}
            </div>
          </div>

          <div class="group-title">FFmpeg</div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">
                {versions.customFfmpeg ? "Пользовательский FFmpeg" : "Встроенный FFmpeg"}
              </span>
              <span class="setting-desc mono"
                >{versions.ffmpeg}<br />{versions.path}</span
              >
            </div>
            <div class="row">
              <button onclick={chooseFfmpeg}>
                <FolderOpen size={15} />
                Указать бинарник
              </button>
              {#if versions.customFfmpeg || pref.ffmpegPath}
                <button class="ghost" onclick={resetFfmpeg}>Встроенный</button>
              {/if}
            </div>
          </div>

          <div class="group-title">Приложение</div>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Linky Desktop</span>
              <span class="setting-desc">
                Версия {versions.app} · Windows x64 · GitHub Releases
                {#if appUpdate.latest}
                  · Доступна <strong style="color: var(--mint)">v{appUpdate.latest}</strong>
                {/if}
              </span>
              {#if appUpdate.phase === "downloading" || appUpdate.phase === "paused"}
                <span class="setting-desc">
                  {#if appUpdate.phase === "paused"}Загрузка приостановлена
                  {:else if downloaded.retry}Повторное подключение · {downloaded.retry}/4
                  {:else if !downloaded.total}Подключение к GitHub…
                  {:else if percent === 100}Проверка файла…
                  {:else}Загрузка{/if}
                  {#if downloaded.total}
                    · {percent}% · {(downloaded.bytes / 1e6).toFixed(1)} из {(downloaded.total / 1e6).toFixed(1)} МБ
                  {/if}
                </span>
                <progress aria-label="Загрузка Linky" max="100" value={percent}></progress>
              {:else if appUpdate.phase === "ready"}
                <span class="setting-desc">Файл проверен. При установке Linky закроется.</span>
              {/if}
              {#if appUpdate.error}<span class="setting-desc" role="alert">{appUpdate.error}</span>{/if}
            </div>
            <div class="row">
              {#if appUpdate.phase === "ready" || appUpdate.phase === "installing"}
                <button class="primary" disabled={appUpdate.phase === "installing"} onclick={installAppUpdate}>
                  Установить v{appUpdate.latest}
                </button>
              {:else if appUpdate.phase === "downloading"}
                <button onclick={() => invoke("pause_app_update")}>Пауза</button>
              {:else if appUpdate.latest}
                <button class="primary" onclick={downloadAppUpdate}>
                  <Download size={15} />{appUpdate.phase === "paused" ? "Продолжить" : "Скачать"}
                </button>
              {:else}
                <button disabled={appUpdate.phase === "checking"} onclick={() => checkAppUpdate()}>
                  <RefreshCw size={15} />{appUpdate.phase === "checking" ? "Проверка…" : "Проверить обновления"}
                </button>
              {/if}
              <button onclick={() => openModal(licensesDialog)}>
                <FileCode2 size={15} />
                Лицензии
              </button>
            </div>
          </div>
          <label class="setting-row">
            <span class="setting-info">
              <span class="setting-label">Скачивать обновления Linky при запуске</span>
              <span class="setting-desc">Загрузка идёт в фоне. Вы сами выбираете, когда установить обновление.</span>
            </span>
            <input type="checkbox" class="switch" bind:checked={pref.autoAppUpdate}
              onchange={(e) => {
                if (e.currentTarget.checked) queueMicrotask(() => {
                  if (appUpdate.latest) void downloadAppUpdate();
                  else void checkAppUpdate(true);
                });
                else if (appUpdate.phase === "downloading") void invoke("pause_app_update");
              }} />
          </label>
        {:else if n === 6}
          <!-- 7. Горячие клавиши -->
          <p class="hint">
            Кликните по полю сочетания и нажмите нужную комбинацию клавиш.
            Конфликты проверяются автоматически.
          </p>

          <div class="setting-row">
            <div class="setting-info">
              <span class="setting-label">Глобальный мини-плеер</span>
              <span class="setting-desc">Системное сочетание (неизменяемое)</span>
            </div>
            <kbd>Alt + Shift + O</kbd>
          </div>

          {#each actions as action, i}
            <div class="setting-row">
              <span class="setting-label">{action}</span>
              <div class="key-input-wrap">
                <input
                  class="key-input"
                  value={pref.keys[i]}
                  readonly
                  aria-label={action}
                  onkeydown={(e) => rebind(e, i)}
                />
                {#if pref.keys[i] !== defaults.keys[i]}
                  <button
                    class="icon"
                    title="Сбросить сочетание"
                    onclick={() => (pref.keys[i] = defaults.keys[i])}
                  >
                    <RotateCcw size={14} />
                  </button>
                {/if}
              </div>
            </div>
          {/each}
        {:else if n === 7}
          <!-- 8. О программе -->
          <div class="about-card">
            <div class="about-brand">
              <img class="about-logo" src={logo} alt="Linky" />
              <div>
                <h2 class="about-title">Lin<em>ky</em></h2>
                <span class="setting-desc"
                  >Локальный видеоклиент без рекламы · Версия {versions.app}</span
                >
              </div>
            </div>

            <div class="about-meta">
              <div class="meta-cell">
                <span>Платформа</span>
                <b>Windows x64 · WebView2</b>
              </div>
              <div class="meta-cell">
                <span>Стек</span>
                <b>Tauri 2 · Svelte 5 · SQLite</b>
              </div>
              <div class="meta-cell">
                <span>Лицензия</span>
                <b>MIT License</b>
              </div>
              <div class="meta-cell">
                <span>Хранение</span>
                <b>100% локально</b>
              </div>
            </div>

            <div class="row about-actions">
              <button class="primary" onclick={copyDiagnostics}>
                <Copy size={15} />
                Скопировать диагностическую информацию
              </button>
              <button onclick={() => openModal(licensesDialog)}>
                <FileCode2 size={15} />
                Открытые лицензии
              </button>
            </div>
          </div>
        {/if}
      </div>
    {/key}
  </div>
</div>

<!-- Модалка подтверждения полного сброса -->
<dialog
  bind:this={confirmDialog}
  onclose={restoreFocus}
  onclick={(e) => backdropClick(e, confirmDialog)}
>
  <div class="modal-inner">
    <div class="row heading">
      <h3>Сбросить всё?</h3>
      <button
        type="button"
        class="icon"
        title="Закрыть"
        onclick={() => closeModal(confirmDialog)}><X /></button
      >
    </div>
    <p>
      Все плейлисты, понравившиеся, история просмотров, подключённые cookies и
      настройки будут безвозвратно удалены.
    </p>
    <div class="row modal-actions">
      <button onclick={() => closeModal(confirmDialog)}>Отмена</button>
      <button class="primary" onclick={wipe}>Сбросить всё</button>
    </div>
  </div>
</dialog>

<!-- Модалка лицензий -->
<dialog
  bind:this={licensesDialog}
  onclose={restoreFocus}
  onclick={(e) => backdropClick(e, licensesDialog)}
>
  <div class="modal-inner">
    <div class="row heading">
      <h3>Лицензии компонентов</h3>
      <button
        type="button"
        class="icon"
        title="Закрыть"
        onclick={() => closeModal(licensesDialog)}><X /></button
      >
    </div>
    <div class="license-list">
      <div><b>Tauri 2</b><span>MIT / Apache-2.0</span></div>
      <div><b>Svelte 5</b><span>MIT</span></div>
      <div><b>hls.js</b><span>Apache-2.0</span></div>
      <div><b>Lucide Icons</b><span>ISC</span></div>
      <div><b>yt-dlp</b><span>Unlicense</span></div>
      <div><b>FFmpeg</b><span>LGPL / GPL</span></div>
      <div><b>Unbounded & Manrope</b><span>SIL OFL 1.1</span></div>
    </div>
    <div class="row modal-actions">
      <button class="primary" onclick={() => closeModal(licensesDialog)}
        >Закрыть</button
      >
    </div>
  </div>
</dialog>

<style>
  progress { width: min(100%, 340px); height: 6px; margin-top: 6px; accent-color: var(--mint); }
  .setting-desc[role="alert"] { color: #ffadad; overflow-wrap: anywhere; }
  .settings-head {
    margin-bottom: 32px;
  }
  .settings-head h1 {
    margin: 6px 0 0;
  }
  .eyebrow {
    display: inline-block;
    font-size: 11px;
    font-weight: 700;
    letter-spacing: 0.14em;
    color: var(--muted);
  }
  .settings {
    display: grid;
    grid-template-columns: clamp(200px, 22vw, 248px) minmax(0, 1fr);
    gap: 40px;
    max-width: 1080px;
    align-items: start;
  }
  nav {
    display: flex;
    flex-direction: column;
    gap: 4px;
    position: sticky;
    top: 12px;
  }
  .nav-pill {
    position: absolute;
    left: 0;
    right: 0;
    top: 0;
    border-radius: 8px;
    background: var(--control);
    pointer-events: none;
    transition:
      transform var(--dur-base) var(--ease-inout),
      height var(--dur-base) var(--ease-inout);
  }
  nav button {
    position: relative;
    z-index: 1;
    background: transparent;
    justify-content: flex-start;
    text-align: left;
    height: auto;
    min-height: 40px;
    padding: 8px 12px;
    color: var(--dim);
    font-weight: 600;
    gap: 10px;
    white-space: normal;
  }
  nav button:hover:not(:disabled) {
    background: #1a1a1a88;
    color: var(--text);
  }
  nav button.active {
    color: var(--mint);
    background: transparent;
  }
  nav button span {
    flex: 1;
  }
  .panel {
    min-width: 0;
  }
  .section-body {
    animation: sectionIn var(--dur-base) var(--ease-out);
  }
  @keyframes sectionIn {
    from {
      opacity: 0;
      transform: translateY(6px);
    }
  }
  .section-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    margin-bottom: 24px;
    flex-wrap: wrap;
  }
  .section-header h2 {
    margin: 0;
  }
  .group-title {
    font-size: 11px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.12em;
    color: var(--muted);
    margin: 32px 0 8px;
  }
  .group-title:first-of-type {
    margin-top: 4px;
  }
  .setting-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 20px;
    min-height: 60px;
    padding: 12px 0;
    border-bottom: 1px solid var(--line);
    flex-wrap: wrap;
  }
  .setting-row.compact {
    min-height: 48px;
    padding: 10px 0;
  }
  .setting-info {
    display: flex;
    flex-direction: column;
    gap: 3px;
    min-width: 0;
    flex: 1 1 220px;
  }
  .setting-label {
    font-size: 14px;
    font-weight: 600;
    color: var(--text);
  }
  .setting-desc {
    font-size: 12px;
    color: var(--dim);
    line-height: 1.5;
    overflow-wrap: anywhere;
  }
  .mono {
    font-family: ui-monospace, "Cascadia Mono", Consolas, monospace;
    font-size: 12px;
  }
  .sub-group {
    padding-left: 16px;
    border-left: 2px solid var(--line);
    margin: 8px 0 12px;
  }
  .codec-badge {
    display: inline-block;
    margin-left: 6px;
    padding: 1px 6px;
    border-radius: 4px;
    background: var(--pop);
    color: var(--muted);
    font-size: 11px;
    font-weight: 600;
  }
  .codec-badge.ok {
    color: var(--soft);
  }
  .slider-control {
    display: flex;
    align-items: center;
    gap: 12px;
    min-width: 200px;
  }
  .slider-control input[type="range"] {
    flex: 1;
    appearance: none;
    height: 4px;
    padding: 0;
    border-radius: 4px;
    background: linear-gradient(
      to right,
      var(--mint) 0%,
      var(--mint) var(--pct, 50%),
      var(--control) var(--pct, 50%),
      var(--control) 100%
    );
    cursor: pointer;
  }
  .slider-control input[type="range"]::-webkit-slider-thumb {
    appearance: none;
    width: 14px;
    height: 14px;
    border-radius: 50%;
    background: var(--mint);
    transition: transform var(--dur-fast) var(--ease-out);
  }
  .slider-control input[type="range"]::-webkit-slider-thumb:hover {
    transform: scale(1.18);
  }
  .slider-value {
    min-width: 48px;
    text-align: right;
    font-size: 13px;
    font-weight: 700;
    color: var(--mint);
    font-variant-numeric: tabular-nums;
  }
  .segmented {
    display: inline-flex;
    align-items: center;
    background: var(--panel);
    padding: 3px;
    border-radius: 9px;
    gap: 2px;
    flex-wrap: wrap;
  }
  .segmented button {
    height: 30px;
    padding: 0 11px;
    font-size: 13px;
    font-weight: 600;
    border-radius: 7px;
    background: transparent;
    color: var(--dim);
    gap: 6px;
  }
  .segmented button:hover:not(:disabled) {
    background: var(--pop);
    color: var(--text);
  }
  .segmented button.selected {
    background: var(--control);
    color: var(--mint);
  }
  input.switch {
    appearance: none;
    width: 40px;
    min-width: 40px;
    height: 22px;
    padding: 3px;
    border-radius: 20px;
    background: #333;
    cursor: pointer;
    transition: background 160ms var(--ease-out);
  }
  input.switch::before {
    content: "";
    display: block;
    width: 16px;
    height: 16px;
    border-radius: 50%;
    background: #f5f5f5;
    transition:
      transform 160ms var(--ease-out),
      background 160ms var(--ease-out);
  }
  input.switch:checked {
    background: var(--mint);
  }
  input.switch:checked::before {
    transform: translateX(18px);
    background: #0b0b0b;
  }
  input.switch:disabled {
    opacity: 0.4;
    cursor: default;
  }
  .callout {
    display: flex;
    align-items: flex-start;
    gap: 14px;
    padding: 16px 18px;
    background: var(--panel);
    border-radius: 10px;
    margin-bottom: 24px;
    color: var(--mint);
  }
  .callout strong {
    display: block;
    color: var(--text);
    font-size: 14px;
    margin-bottom: 4px;
  }
  .callout p {
    margin: 0;
    font-size: 13px;
    line-height: 1.55;
    color: var(--dim);
  }
  .account-block {
    padding: 20px 0 24px;
    border-bottom: 1px solid var(--line);
  }
  .account-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    flex-wrap: wrap;
    margin-bottom: 14px;
  }
  .account-head h3 {
    margin: 0 0 6px;
    font-family: "Unbounded Variable", sans-serif;
    font-size: 18px;
    font-weight: 700;
  }
  .status-pill {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    font-size: 12px;
    font-weight: 600;
    color: var(--muted);
  }
  .status-pill.connected {
    color: var(--mint);
  }
  .status-dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: var(--muted);
    display: inline-block;
    flex: none;
  }
  .status-dot.on {
    background: var(--mint);
  }
  .account-controls {
    padding-left: 2px;
  }
  .account-actions {
    display: flex;
    align-items: center;
    gap: 10px;
    flex-wrap: wrap;
    padding-top: 12px;
  }
  .ghost {
    background: transparent;
    color: var(--dim);
  }
  .ghost:hover:not(:disabled) {
    background: var(--control);
    color: var(--text);
  }
  .danger-ghost {
    background: var(--pop);
    color: #f08a8a;
  }
  .danger-ghost:hover:not(:disabled) {
    background: #361d1d;
    color: #ffb3b3;
  }
  .danger-row {
    border-bottom: 0;
    margin-top: 12px;
  }
  .hint {
    margin: 0 0 16px;
    font-size: 13px;
    color: var(--dim);
  }
  .key-input-wrap {
    display: flex;
    align-items: center;
    gap: 6px;
  }
  .key-input {
    width: 156px;
    text-align: center;
    font-family: ui-monospace, "Cascadia Mono", Consolas, monospace;
    font-size: 13px;
    font-weight: 600;
    cursor: pointer;
  }
  kbd {
    display: inline-flex;
    align-items: center;
    height: 32px;
    padding: 0 12px;
    border-radius: 8px;
    background: var(--panel);
    color: var(--dim);
    font-family: ui-monospace, "Cascadia Mono", Consolas, monospace;
    font-size: 12px;
  }
  .about-card {
    display: flex;
    flex-direction: column;
    gap: 28px;
  }
  .about-brand {
    display: flex;
    align-items: center;
    gap: 18px;
  }
  .about-logo {
    width: 56px;
    height: 56px;
    flex: none;
    object-fit: contain;
    filter: sepia(0.4) hue-rotate(95deg) saturate(1.7);
  }
  .about-title {
    margin: 0 0 4px;
    font-size: 32px;
    font-weight: 800;
  }
  .about-meta {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
    gap: 16px;
    padding: 20px 0;
    border-top: 1px solid var(--line);
    border-bottom: 1px solid var(--line);
  }
  .meta-cell {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .meta-cell span {
    font-size: 12px;
    color: var(--muted);
  }
  .meta-cell b {
    font-size: 14px;
    color: var(--text);
  }
  .about-actions {
    flex-wrap: wrap;
    gap: 12px;
  }
  .modal-inner {
    display: flex;
    flex-direction: column;
  }
  .modal-actions {
    justify-content: flex-end;
    margin-top: 16px;
    gap: 10px;
  }
  .modal-actions .primary {
    margin-top: 0;
  }
  .license-list {
    display: flex;
    flex-direction: column;
  }
  .license-list > div {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 10px 0;
    border-bottom: 1px solid var(--line);
    font-size: 13px;
  }
  .license-list span {
    color: var(--dim);
  }
  @container (max-width: 780px) {
    .settings {
      grid-template-columns: 1fr;
      gap: 20px;
    }
    nav {
      position: static;
      flex-direction: row;
      overflow-x: auto;
      scrollbar-width: none;
      padding-bottom: 4px;
    }
    .nav-pill {
      display: none;
    }
    nav button {
      white-space: nowrap;
      flex: none;
    }
    nav button.active {
      background: var(--control);
    }
  }
</style>
