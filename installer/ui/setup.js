const byId = (id) => document.getElementById(id);
const { invoke } = window.__TAURI__.core;
const win = window.__TAURI__.window.getCurrentWindow();
const input = byId("path");
let exe,
  busy = false;

function drawWave() {
  const ctx = byId("wave").getContext("2d");
  ctx.scale(2, 2);
  // A folded ribbon of halftone dots, in the same palette as the home screen.
  for (let x = 225; x < 745; x += 5.2) {
    const t = (x - 225) / 490;
    for (let j = 0; j <= 28; j++) {
      const row = j / 28;
      const phase = 7.3 * t - 1.65 * row;
      const y =
        81 + 42 * Math.sin(phase) + (row - 0.5) * (48 + 63 * Math.cos(t * 6.9));
      const fade =
        Math.min(1, t * 3.1) * Math.pow(Math.sin(Math.PI * row), 0.52);
      const light = (0.66 + 0.34 * Math.cos(phase - 1.6)) * fade;
      const radius = 0.28 + 1.95 * light;
      ctx.fillStyle = "rgba(194,250,231," + (0.09 + 0.91 * light) + ")";
      ctx.beginPath();
      ctx.arc(x, y, radius, 0, Math.PI * 2);
      ctx.fill();
    }
  }
}
drawWave();

function show(name) {
  for (const section of document.querySelectorAll("section"))
    section.hidden = section.id !== name;
  busy = name === "progress";
  byId("close").disabled = busy;
}

function fail(title, reason, retry) {
  byId("error-title").textContent = title;
  byId("reason").textContent = String(reason);
  byId("retry").onclick = retry;
  show("failure");
}

function update({ percent, stage, detail }) {
  byId("percent").textContent = percent + "%";
  byId("bar").value = percent;
  byId("stage").textContent = stage;
  byId("file").textContent = detail;
}

async function setup() {
  try {
    const info = await invoke("setup_info");
    byId("version").textContent = "Для Windows   ·   Версия " + info.version;
    byId("size").textContent = "На диске потребуется " + info.size + " МБ";
    input.value = info.dir;
    byId("install").disabled = false;
    show("config");
  } catch (e) {
    fail("Не удалось открыть установщик", e, setup);
  }
}

async function install() {
  if (busy) return;
  if (!input.value.trim()) {
    input.focus();
    return;
  }
  update({ percent: 0, stage: "Подготовка", detail: "" });
  show("progress");
  try {
    exe = await invoke("run_install", {
      installDir: input.value.trim(),
      desktopShortcut: byId("desktop").checked,
      startShortcut: byId("start").checked,
    });
    byId("destination").textContent = input.value.trim();
    show("done");
    byId("launch").focus();
  } catch (e) {
    fail("Не удалось установить Linky", e, install);
  }
}

async function launch() {
  if (!exe || busy) return;
  busy = true;
  try {
    await invoke("launch_app", { exePath: exe });
    busy = false;
    await win.close();
  } catch (e) {
    fail("Не удалось открыть Linky", e, launch);
  }
}

byId("min").onclick = () => win.minimize();
for (const id of ["close", "finish", "cancel"])
  byId(id).onclick = () => win.close();
win.onCloseRequested((e) => {
  if (busy) e.preventDefault();
});
byId("back").onclick = () => show(exe ? "done" : "config");
byId("install").onclick = install;
byId("launch").onclick = launch;
byId("browse").onclick = async () => {
  try {
    const path = await invoke("pick_dir", { current: input.value });
    if (path) input.value = path;
  } catch (e) {
    fail("Не удалось выбрать папку", e, byId("browse").onclick);
  }
};
input.addEventListener("keydown", (e) => {
  if (e.key === "Enter" && !byId("install").disabled) void install();
});
window.__TAURI__.event
  .listen("install-progress", (e) => update(e.payload))
  .then(setup)
  .catch((e) =>
    fail("Не удалось открыть установщик", e, () => location.reload()),
  );
