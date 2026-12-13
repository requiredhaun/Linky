import "@fontsource-variable/manrope";
import "@fontsource-variable/unbounded";
import "./style.css";
import { mount } from "svelte";
import { getCurrentWindow } from "@tauri-apps/api/window";
const target = document.getElementById("app")!;
if (getCurrentWindow().label === "mini") {
  document.body.style.background = "transparent";
  import("./Mini.svelte").then(({ default: Panel }) =>
    mount(Panel, { target }),
  );
} else {
  import("./App.svelte").then(({ default: App }) => mount(App, { target }));
}
