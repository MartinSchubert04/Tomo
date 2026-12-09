<script lang="ts">
  // Ajustes: apariencia (idioma, tema, paleta, reducir animaciones), lectura (los valores por
  // defecto del lector en este dispositivo), fuentes (fijadas, NSFW) y la cuenta (contraseña,
  // salir). Las secciones recuerdan si estan abiertas.
  import { ArrowDown, ArrowUp, BookOpenText, CircleArrowUp, Download, Keyboard, KeyRound, LogOut, Palette, Puzzle, Server, UserRound, X } from "@lucide/svelte";
  import { appUpdate, tapUpdate, updateLine } from "../lib/appUpdate.svelte";
  import { chapterLangs, DEFAULT_CHAPTER_LANGS, langBadge } from "../lib/chapters";
  import { SHORTCUTS } from "../lib/shortcuts";
  import Section from "../components/Section.svelte";
  import Seg from "../components/Seg.svelte";
  import Select from "../components/Select.svelte";
  import Switch from "../components/Switch.svelte";
  import { api, errText } from "../lib/api";
  import { brand } from "../lib/brand";
  import { i18n, setLang, t, UI_LANGS, type Lang } from "../lib/i18n.svelte";
  import { bookPrefs, mangaPrefs, saveBookPrefs, saveMangaPrefs, type ReadDir, type ReadMode } from "../lib/readerPrefs.svelte";
  import { applyReduceMotion, logout, session, setPrefs } from "../lib/session.svelte";
  import { scale, setScale, UI_SCALES, type UiScale } from "../lib/scale.svelte";
  import { installedLangs, isPinned, loadSources, setSourceLangs, sourceLangs, sources, togglePin, visibleSources } from "../lib/sources.svelte";
  import { allPalettes, applyTheme, currentPalette, look, palettesOf, THEMES, type ThemeId } from "../lib/themes.svelte";
  import { inApp, openServers } from "../lib/shell";
  import { toast } from "../lib/toast.svelte";

  loadSources().catch(() => {});
  // Celular o tablet sin teclado: los atajos no sirven.
  const touchOnly = matchMedia("(hover: none) and (pointer: coarse)").matches;

  const theme = $derived(look.theme);
  const palette = $derived(currentPalette(look.theme));
  const swatchOf = (th: ThemeId) => palettesOf(th).find((p) => p.id === currentPalette(th))?.swatch ?? ["#000", "#000", "#000"];
  const themeName = $derived(THEMES.find((th) => th.id === theme)?.name ?? "");
  const paletteName = $derived(palettesOf(theme).find((p) => p.id === palette)?.name ?? "");

  function pickTheme(th: ThemeId) {
    const go = () => {
      applyTheme(th);
      setPrefs({ theme: th, palettes: allPalettes() });
    };
    // Cambio de tema con un fundido de toda la pantalla (si el navegador lo soporta).
    if (document.startViewTransition && !document.documentElement.hasAttribute("data-reduce-motion")) document.startViewTransition(go);
    else go();
  }
  function pickPalette(p: string) {
    applyTheme(theme, p);
    setPrefs({ palettes: allPalettes() });
  }
  function pickLang(l: Lang) {
    setLang(l);
    setPrefs({ lang: l });
  }

  let current = $state("");
  let next = $state("");
  let busy = $state(false);
  async function changePassword(e: Event) {
    e.preventDefault();
    if (next.length < 6) return toast(t("settings.passwordShort"), true);
    busy = true;
    try {
      await api.changePassword(current, next);
      current = next = "";
      toast(t("settings.passwordChanged"));
    } catch (err) {
      toast(errText(err), true);
    } finally {
      busy = false;
    }
  }

  const pinned = $derived((sources.list ? visibleSources(sources.list, true) : []).filter((s) => isPinned(s.id)));

  // Tamaño de la interfaz: "Auto (133 %)" dice cuanto da en esta pantalla.
  const scaleOptions = $derived(
    UI_SCALES.map((v) => ({
      value: v,
      label: v === "auto" ? t("settings.uiScaleAuto", { pct: Math.round(scale.factor * 100) }) : `${v} %`,
    })),
  );
  const autoPct = $derived(scale.pref === "auto" ? Math.round(scale.factor * 100) : 0);

  // Idiomas de las fuentes: nombre en el idioma de la interfaz ("es-419" → "español
  // latinoamericano"); "all" son las que traen varios idiomas.
  function langName(code: string): string {
    if (code === "all") return t("settings.langAll");
    try {
      const n = new Intl.DisplayNames([i18n.lang], { type: "language" }).of(code);
      return n ? n.charAt(0).toUpperCase() + n.slice(1) : code;
    } catch {
      return code;
    }
  }
  const langs = $derived(sources.list ? installedLangs(sources.list) : []);
  // Idiomas de los capitulos, en orden (el primero que tenga un numero es el que se abre).
  const COMMON_LANGS = ["es-419", "es", "en", "pt-br", "fr", "it", "de", "ja", "ko", "zh"];
  const chLangs = $derived(session.prefs.chapterLangs ?? DEFAULT_CHAPTER_LANGS);
  const addable = $derived(COMMON_LANGS.filter((l) => !chLangs.includes(l)).map((l) => ({ value: l, label: langName(l) })));
  function setChLangs(v: string[]) {
    setPrefs({ chapterLangs: v });
  }
  function moveLang(i: number, d: number) {
    const v = [...chapterLangs()];
    const j = i + d;
    if (j < 0 || j >= v.length) return;
    [v[i], v[j]] = [v[j], v[i]];
    setChLangs(v);
  }

  function toggleLang(code: string) {
    const cur = sourceLangs();
    setSourceLangs(cur.includes(code) ? cur.filter((x) => x !== code) : [...cur, code]);
  }
</script>

<div class="view">
  <div class="page-head"><h1>{t("nav.settings")}</h1></div>
  <div class="sections">
    <Section id="appearance" title={t("settings.look")} icon={Palette} summary="{themeName} · {paletteName}">
      <div class="field">
        {t("common.uiLanguage")}
        <Seg value={i18n.lang} options={UI_LANGS} onchange={(v) => pickLang(v)} />
      </div>
      <div class="sub">{t("settings.theme")}</div>
      <div class="themes">
        {#each THEMES as th, i (th.id)}
          {@const sw = swatchOf(th.id)}
          <button class="theme card stagger" style="--i: {i}" class:on={theme === th.id} onclick={() => pickTheme(th.id)}>
            <div class="sw" style="background: linear-gradient(135deg, {sw[0]} 0 45%, {sw[1]} 45% 75%, {sw[2]} 75%)">
              <span class="mini-cover" style="background: {sw[1]}; border-color: {sw[2]}"></span>
              <span class="mini-cover" style="background: {sw[0]}; border-color: {sw[2]}"></span>
              <span class="mini-bar" style="background: {sw[2]}"></span>
            </div>
            <span>{th.name}</span>
          </button>
        {/each}
      </div>
      <div class="sub">{t("settings.paletteFor", { theme: themeName })}</div>
      <div class="palettes">
        {#each palettesOf(theme) as p (p.id)}
          <button class="pal" class:on={palette === p.id} onclick={() => pickPalette(p.id)}>
            <span class="dots">{#each p.swatch as c, j (j)}<span style="background: {c}"></span>{/each}</span>
            {p.name}
          </button>
        {/each}
      </div>
      <div class="field narrow">
        {t("settings.uiScale")}
        <Select value={scale.pref} options={scaleOptions} onchange={(v: UiScale) => setScale(v)} />
        <span class="hint">{autoPct ? t("settings.uiScaleHintAuto", { pct: autoPct }) : t("settings.uiScaleHint")}</span>
      </div>
      <Switch
        checked={!!session.prefs.reduceMotion}
        onchange={(v) => {
          applyReduceMotion(v);
          setPrefs({ reduceMotion: v });
        }}>{t("settings.reduceMotion")}</Switch
      >
    </Section>

    <Section id="reading" title={t("settings.reading")} icon={BookOpenText} summary={t(`reader.mode.${mangaPrefs.mode}`)}>
      <div class="hint-top faint">{t("settings.readingHint")}</div>
      <div class="grid2">
        <div class="field">
          {t("reader.mode")}
          <Seg
            value={mangaPrefs.mode}
            options={[
              { value: "cascade" as ReadMode, label: t("reader.mode.cascade") },
              { value: "paged" as ReadMode, label: t("reader.mode.paged") },
              { value: "double" as ReadMode, label: t("reader.mode.double") },
            ]}
            onchange={(v) => ((mangaPrefs.mode = v), saveMangaPrefs())}
          />
        </div>
        <div class="field">
          {t("reader.direction")}
          <Seg
            value={mangaPrefs.dir}
            options={[
              { value: "rtl" as ReadDir, label: t("reader.dir.rtl") },
              { value: "ltr" as ReadDir, label: t("reader.dir.ltr") },
            ]}
            onchange={(v) => ((mangaPrefs.dir = v), saveMangaPrefs())}
          />
        </div>
      </div>
      <Switch checked={mangaPrefs.autoNext} onchange={(v) => ((mangaPrefs.autoNext = v), saveMangaPrefs())}>{t("reader.autoNext")}</Switch>
      <div class="sub">{t("settings.chapterLangs")}</div>
      <div class="hint-top faint">{t("settings.chapterLangsHint")}</div>
      <div class="langs">
        {#each chLangs as l, i (l)}
          <div class="lang-row">
            <span class="badge mono">{langBadge(l)}</span>
            <span class="grow">{langName(l)}</span>
            <button class="icon-btn" disabled={i === 0} onclick={() => moveLang(i, -1)} title={t("settings.moveUp")} aria-label={t("settings.moveUp")}><ArrowUp size={15} /></button>
            <button class="icon-btn" disabled={i === chLangs.length - 1} onclick={() => moveLang(i, 1)} title={t("settings.moveDown")} aria-label={t("settings.moveDown")}><ArrowDown size={15} /></button>
            <button class="icon-btn" disabled={chLangs.length === 1} onclick={() => setChLangs(chLangs.filter((x) => x !== l))} title={t("common.delete")} aria-label={t("common.delete")}><X size={15} /></button>
          </div>
        {/each}
        {#if addable.length}
          <div class="add-lang">
            <Select value={""} placeholder={t("settings.addLang")} options={addable} onchange={(v: string) => v && setChLangs([...chLangs, v])} />
          </div>
        {/if}
      </div>
      <div class="grid2">
        <label class="field">
          <span class="row">{t("reader.wheelStep")}<span class="grow"></span><span class="mono">{mangaPrefs.wheelStep} %</span></span>
          <input type="range" min="50" max="400" step="10" bind:value={mangaPrefs.wheelStep} onchange={saveMangaPrefs} />
          <span class="hint">{t("reader.wheelStepHint")}</span>
        </label>
        <label class="field">
          <span class="row">{t("reader.keyStep")}<span class="grow"></span><span class="mono">{mangaPrefs.keyStep} %</span></span>
          <input type="range" min="25" max="100" step="5" bind:value={mangaPrefs.keyStep} onchange={saveMangaPrefs} />
          <span class="hint">{t("reader.keyStepHint")}</span>
        </label>
      </div>
      <div class="field">
        {t("settings.bookFlow")}
        <Seg
          value={bookPrefs.flow}
          options={[
            { value: "paginated" as const, label: t("book.flow.paginated") },
            { value: "scrolled" as const, label: t("book.flow.scrolled") },
          ]}
          onchange={(v) => ((bookPrefs.flow = v), saveBookPrefs())}
        />
      </div>
    </Section>

    <Section id="sources" title={t("settings.sources")} icon={Puzzle} summary={t("settings.pinnedN", { n: pinned.length })}>
      {#if langs.length > 1}
        <div class="sub">{t("settings.sourceLangs")}</div>
        <div class="hint-top faint">{t("settings.sourceLangsHint")}</div>
        <div class="srcs">
          {#each langs as code (code)}
            <button class="pick" class:on={sourceLangs().includes(code)} onclick={() => toggleLang(code)}>
              {langName(code)}<span class="code">{code.toUpperCase()}</span>
            </button>
          {/each}
        </div>
        <div class="sub">{t("settings.pinned")}</div>
      {/if}
      <div class="hint-top faint">{t("settings.sourcesHint")}</div>
      {#if sources.list?.length}
        <div class="srcs">
          {#each visibleSources(sources.list) as s (s.id)}
            <button class="pick" class:on={isPinned(s.id)} onclick={() => togglePin(s.id)}>
              <img src={s.icon} alt="" loading="lazy" />{s.name}
            </button>
          {/each}
        </div>
      {:else if sources.list}
        <div class="faint">{t("home.noSources")}</div>
      {/if}
      <Switch checked={!!session.prefs.nsfw} onchange={(v) => setPrefs({ nsfw: v })}>{t("settings.nsfw")}</Switch>
    </Section>

    {#if !touchOnly}
    <Section id="keys" title={t("keys.title")} icon={Keyboard} summary="/ · G H · R">
      {#each SHORTCUTS as g (g.title)}
        <div class="sub">{t(g.title)}</div>
        <div class="keys">
          {#each g.items as k (k.label)}
            <div class="key-row">
              <span class="grow">{t(k.label)}</span>
              <span class="kbds">{#each k.keys as kk (kk)}<kbd>{kk}</kbd>{/each}</span>
            </div>
          {/each}
        </div>
      {/each}
    </Section>
    {/if}

    <Section id="account" title={t("settings.account")} icon={UserRound} summary={session.user?.name ?? ""}>
      <form class="pw" onsubmit={changePassword}>
        <div class="sub"><KeyRound size={13} />{t("settings.changePassword")}</div>
        <div class="grid2">
          <label class="field">{t("settings.currentPassword")}<input type="password" bind:value={current} autocomplete="current-password" /></label>
          <label class="field">{t("settings.newPassword")}<input type="password" bind:value={next} autocomplete="new-password" /></label>
        </div>
        <div><button class="btn primary" disabled={busy || !current || !next}>{t("settings.savePassword")}</button></div>
      </form>
      <div class="row-btns">
        <button class="btn danger" onclick={logout}><LogOut size={15} />{t("nav.logout")}</button>
        {#if inApp}<button class="btn" onclick={openServers}><Server size={15} />{t("settings.servers")}</button>{/if}
        {#if appUpdate.s && appUpdate.s.status !== "off"}
          <button class="btn" class:primary={appUpdate.s.status === "ready"} onclick={tapUpdate}>
            {#if appUpdate.s.status === "ready"}<CircleArrowUp size={15} />{:else}<Download size={15} />{/if}{t("update.title")} · {updateLine(appUpdate.s)}
          </button>
        {/if}
      </div>
    </Section>
  </div>
  <div class="about faint">{brand.name}</div>
</div>

<style>
  .row-btns {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }
  .sections {
    display: flex;
    flex-direction: column;
    gap: 10px;
    max-width: 980px;
    margin-inline: auto;
  }
  .page-head,
  .about {
    max-width: 980px;
    margin-inline: auto;
  }
  .sub {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 12px;
    font-weight: 600;
    color: var(--text-3);
    text-transform: uppercase;
    letter-spacing: 0.06em;
    margin-bottom: -6px;
  }
  .hint-top {
    font-size: 12.5px;
    margin-top: -4px;
  }
  .themes {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(140px, 1fr));
    gap: 12px;
  }
  .theme {
    padding: 8px;
    display: flex;
    flex-direction: column;
    gap: 8px;
    text-align: left;
    font-weight: 600;
    transition:
      transform 0.2s cubic-bezier(0.2, 0.8, 0.2, 1),
      outline-color 0.2s;
  }
  .theme:hover {
    transform: translateY(-2px);
  }
  .theme.on {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }
  .sw {
    position: relative;
    height: 64px;
    border-radius: var(--radius-sm);
    border: 1px solid color-mix(in srgb, var(--text) 18%, transparent);
    overflow: hidden;
  }
  .mini-cover {
    position: absolute;
    bottom: 8px;
    width: 18px;
    height: 27px;
    border-radius: 3px;
    border: 1.5px solid;
  }
  .mini-cover:nth-child(1) {
    left: 10px;
  }
  .mini-cover:nth-child(2) {
    left: 33px;
  }
  .mini-bar {
    position: absolute;
    left: 10px;
    top: 9px;
    width: 40%;
    height: 5px;
    border-radius: 3px;
  }
  .palettes {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }
  .pal {
    display: inline-flex;
    align-items: center;
    gap: 9px;
    height: 34px;
    padding: 0 13px 0 8px;
    border-radius: 999px;
    background: var(--panel);
    border: var(--border) solid var(--line);
    font-weight: 550;
    transition:
      border-color 0.15s,
      transform 0.15s;
  }
  .pal:hover {
    border-color: var(--line-strong);
    transform: translateY(-1px);
  }
  .pal.on {
    border-color: var(--accent);
    box-shadow: 0 0 0 1px var(--accent);
  }
  .dots {
    display: inline-flex;
    padding-left: 5px;
  }
  .dots span {
    width: 16px;
    height: 16px;
    border-radius: 50%;
    border: 1.5px solid var(--panel);
    margin-left: -5px;
  }
  .srcs {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }
  .langs {
    display: flex;
    flex-direction: column;
    gap: 4px;
    max-width: 460px;
  }
  .lang-row {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 4px 4px 4px 8px;
    border-radius: var(--radius-sm);
    background: var(--panel-2);
    border: var(--border) solid var(--line);
  }
  .lang-row .icon-btn {
    width: 30px;
    height: 30px;
  }
  .badge {
    min-width: 34px;
    text-align: center;
    font-size: 11px;
    font-weight: 700;
    color: var(--accent);
  }
  .add-lang {
    margin-top: 4px;
  }
  .keys {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
    gap: 2px 24px;
  }
  .key-row {
    display: flex;
    align-items: center;
    gap: 10px;
    min-height: 34px;
    border-bottom: var(--border) solid var(--line);
  }
  .kbds {
    display: inline-flex;
    gap: 4px;
  }
  .narrow {
    max-width: 320px;
  }
  .code {
    font-size: 10.5px;
    font-weight: 700;
    opacity: 0.55;
  }
  .srcs img {
    width: 18px;
    height: 18px;
    border-radius: 5px;
  }
  .pw {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
  .about {
    margin-top: 24px;
    font-size: 12px;
  }
</style>
