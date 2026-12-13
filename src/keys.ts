export function combo(e: KeyboardEvent) {
  return [
    e.ctrlKey ? "Ctrl" : "",
    e.shiftKey ? "Shift" : "",
    e.altKey ? "Alt" : "",
    e.code.replace(/^Key/, "").replace("Slash", "/"),
  ]
    .filter(Boolean)
    .join("+");
}
