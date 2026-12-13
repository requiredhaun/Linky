import "@fontsource-variable/manrope";
import "@fontsource-variable/unbounded";
import "./style.css";
import { mount } from "svelte";
import App from "./App.svelte";
mount(App, { target: document.getElementById("app")! });
