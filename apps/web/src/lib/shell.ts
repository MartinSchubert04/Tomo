// La app de Android (apps/mobile, docs/mobile.md): una WebView que abre esta misma interfaz desde
// el server. La app le da a este origen el objeto `LibraryApp` (postMessage con JSON); en el
// navegador no existe y todo esto no hace nada.
//
// Mensajes a la app: `theme` (el fondo del tema, para las barras del sistema), `immersive` (los
// lectores: sin barras y la pantalla prendida), `server` (la pantalla de las direcciones del server)
// y `update` (las actualizaciones de la app, lib/appUpdate.svelte.ts).
// La app llama a `window.__libraryBack()` con el botón atrás: true si la interfaz lo usó, false
// para que la app pase a segundo plano. Solo se agregan mensajes, nunca se cambian: un APK viejo
// ignora los que no conoce.
import { back, route } from "./router.svelte";

type Bridge = { postMessage(msg: string): void };
const bridge = (window as unknown as { LibraryApp?: Bridge }).LibraryApp;

/** Corre adentro de la app de Android. */
export const inApp = !!bridge;

export function send(m: Record<string, unknown>) {
  try {
    bridge?.postMessage(JSON.stringify(m));
  } catch {}
}

/** El fondo del tema, en #rrggbb (la app no entiende `oklch()` ni `color-mix()`). */
export function shellTheme(css: string) {
  if (!bridge) return;
  const c = document.createElement("canvas").getContext("2d", { willReadFrequently: true });
  if (!c) return;
  c.fillStyle = css;
  c.fillRect(0, 0, 1, 1);
  const [r, g, b] = c.getImageData(0, 0, 1, 1).data;
  send({ t: "theme", bg: "#" + [r, g, b].map((v) => v.toString(16).padStart(2, "0")).join("") });
}
export const shellImmersive = (on: boolean) => send({ t: "immersive", on });
/** Abre la pantalla de las direcciones del server (agregar, quitar, elegir la preferida). */
export const openServers = () => send({ t: "server" });

/** Atrás del sistema: lo mismo que Esc (cierra menús, paneles y diálogos; el lector vuelve a la
 *  ficha) y, si nada lo usó, la vista anterior. En el inicio, false: la app se va al fondo. */
function systemBack(): boolean {
  const target = (document.activeElement as HTMLElement | null) ?? document.body;
  const ev = new KeyboardEvent("keydown", { key: "Escape", bubbles: true, cancelable: true });
  target.dispatchEvent(ev);
  if (ev.defaultPrevented) return true;
  if (route.view === "home") return false;
  back("/");
  return true;
}

if (inApp) {
  (window as unknown as { __libraryBack: () => boolean }).__libraryBack = systemBack;
  // El tema con el que arranca la página (lo pone themes.svelte.ts sin pasar por applyTheme):
  // sin esto las barras quedan con el color de la página anterior (otra dirección, otro usuario).
  requestAnimationFrame(() => {
    const bg = getComputedStyle(document.documentElement).getPropertyValue("--bg").trim();
    if (bg) shellTheme(bg);
  });
}
