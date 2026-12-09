// "Actualizar" de la app de Android, como el de Haze (docs/mobile.md): la app baja la versión nueva
// de fondo y la interfaz muestra cómo va ("Bajando 0.6.0… 42 %", "0.6.0 lista · tocá para
// instalar") en el menú Más y en Ajustes. Tocar busca ya o, si está lista, la instala: Android
// cierra la app para reemplazarla y al abrirla vuelve a la misma pantalla.
//
// Puente (lib/shell.ts): la interfaz manda `{t:"update", do:"state"|"check"|"install"}` y la app
// contesta llamando a `window.__libraryUpdate(estado)` cada vez que cambia. Un APK viejo no conoce
// el mensaje: nunca contesta y no se muestra nada.
import { brand } from "./brand";
import { t } from "./i18n.svelte";
import { inApp, send } from "./shell";
import { toast } from "./toast.svelte";

export type UpdateState = {
  /** La versión instalada. */
  current: string;
  /** off: build sin actualizaciones (debug); latest y error: resultado de la última búsqueda. */
  status: "off" | "idle" | "checking" | "downloading" | "ready" | "installing" | "latest" | "error";
  /** La versión nueva (downloading, ready, installing). */
  version?: string;
  /** 0 a 1 (downloading). */
  progress?: number;
  error?: string;
};

export const appUpdate = $state<{ s: UpdateState | null }>({ s: null });
/** Se tocó "Actualizar": se avisa cómo terminó la búsqueda. */
let asked = false;

function onState(s: UpdateState) {
  const prev = appUpdate.s;
  appUpdate.s = s;
  // Terminó de bajarse sola mientras se usaba la app: un aviso (al abrirla ya lista, solo el punto en Más).
  if (!asked && prev && prev.status !== "ready" && s.status === "ready") toast(t("update.readyToast", { name: brand.name, v: s.version ?? "" }));
  if (!asked) return;
  if (s.status === "latest") toast(t("update.latest", { v: s.current }));
  else if (s.status === "error") toast(t("update.failed", { e: s.error ?? "" }), true);
  else if (s.status === "ready") toast(t("update.readyToast", { name: brand.name, v: s.version ?? "" }));
  else return;
  asked = false;
}

if (inApp) {
  (window as unknown as { __libraryUpdate: (s: UpdateState) => void }).__libraryUpdate = onState;
  send({ t: "update", do: "state" });
}

/** Lo que dice el botón debajo de "Actualizar". */
export function updateLine(s: UpdateState): string {
  const v = s.version ?? "";
  switch (s.status) {
    case "checking":
      return t("update.checking");
    case "downloading":
      return t("update.downloading", { v, p: Math.round((s.progress ?? 0) * 100) });
    case "ready":
      return t("update.ready", { v });
    case "installing":
      return t("update.installing", { v });
    default:
      return t("update.version", { v: s.current });
  }
}

/** Tocar "Actualizar": instala si está lista; si no, busca ya (lo que esté en curso sigue solo). */
export function tapUpdate() {
  const s = appUpdate.s;
  if (!s || s.status === "off") return;
  if (s.status === "ready") return send({ t: "update", do: "install" });
  if (s.status === "checking" || s.status === "downloading" || s.status === "installing") {
    asked = true;
    return;
  }
  asked = true;
  send({ t: "update", do: "check" });
}
