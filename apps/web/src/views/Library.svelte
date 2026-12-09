<script lang="ts">
  // Biblioteca: pestañas por estado (con cuantos hay), favoritos, orden y la grilla con los
  // capitulos sin leer. La pestaña y el orden quedan en la URL. "Puntaje" ordena por el
  // puntaje de AniList ponderado por la cantidad de votos (lib/format.ts weightedRating).
  import { Check, Compass, Heart, LibraryBig, Trash2 } from "@lucide/svelte";
  import CoverCard from "../components/CoverCard.svelte";
  import CoverGrid from "../components/CoverGrid.svelte";
  import PopMenu, { type PopItem } from "../components/PopMenu.svelte";
  import Select from "../components/Select.svelte";
  import { api } from "../lib/api";
  import { ratingScore, weightedRating } from "../lib/format";
  import { num, t } from "../lib/i18n.svelte";
  import { go, route, setQuery } from "../lib/router.svelte";
  import { attempt } from "../lib/toast.svelte";
  import { LIBRARY_STATUSES, type LibraryEntry, type LibraryStatus } from "../lib/types";

  type Tab = LibraryStatus | "all" | "favorite";
  type Sort = "read" | "added" | "title" | "unread" | "updated" | "rating";

  let entries = $state<LibraryEntry[] | null>(null);
  let menu = $state<{ x: number; y: number; items: PopItem[] } | null>(null);
  api.library().then((l) => (entries = l)).catch(() => (entries = []));

  const tab = $derived((route.query.get("tab") as Tab) || "reading");
  const sort = $derived((route.query.get("sort") as Sort) || "read");

  const counts = $derived.by(() => {
    const c: Record<string, number> = { all: 0, favorite: 0 };
    for (const e of entries ?? []) {
      c.all++;
      // Sin estado: solo por el corazon (cuenta en Favoritos y Todo).
      if (e.status) c[e.status] = (c[e.status] ?? 0) + 1;
      if (e.favorite) c.favorite++;
    }
    return c;
  });

  // El ponderado sale de toda la biblioteca (promedio y mediana de votos), no de la pestaña.
  const weighted = $derived(weightedRating((entries ?? []).map((e) => e.rating)));

  const shown = $derived.by(() => {
    if (!entries) return null;
    const l = entries.filter((e) => tab === "all" || (tab === "favorite" ? e.favorite : e.status === tab));
    const w = new Map(l.map((e) => [e.work.id, weighted(e.rating) ?? -1]));
    const by: Record<Sort, (a: LibraryEntry, b: LibraryEntry) => number> = {
      read: (a, b) => (b.lastReadAt ?? 0) - (a.lastReadAt ?? 0),
      added: (a, b) => b.addedAt - a.addedAt,
      title: (a, b) => a.work.title.localeCompare(b.work.title),
      unread: (a, b) => (b.unread ?? 0) - (a.unread ?? 0),
      updated: (a, b) => (b.latestChapterAt ?? 0) - (a.latestChapterAt ?? 0),
      rating: (a, b) => w.get(b.work.id)! - w.get(a.work.id)!,
    };
    return [...l].sort(by[sort]);
  });

  const tabs = $derived<{ id: Tab; label: string }[]>([
    ...LIBRARY_STATUSES.map((s) => ({ id: s as Tab, label: t(`status.${s}`) })),
    { id: "favorite", label: t("library.favorites") },
    { id: "all", label: t("library.all") },
  ]);

  /** Lo que devolvio el server: la entrada nueva, o null si se fue (estaba solo por el corazon). */
  function replace(id: string, n: LibraryEntry | null) {
    entries = n ? (entries ?? []).map((x) => (x.work.id === id ? n : x)) : (entries ?? []).filter((x) => x.work.id !== id);
  }

  /** Debajo de la portada: la fuente, o el puntaje si se ordena por calificacion. */
  function sub(e: LibraryEntry): string {
    if (e.work.kind === "book") return (e.work.format ?? "").toUpperCase();
    if (sort !== "rating") return e.work.source ?? "";
    return e.rating ? `★ ${ratingScore(e.rating)} (${num(e.rating.votes)})` : t("library.noRating");
  }

  function entryMenu(e: LibraryEntry, x: number, y: number) {
    menu = {
      x,
      y,
      items: [
        ...LIBRARY_STATUSES.map((s) => ({
          label: t(`status.${s}`),
          icon: e.status === s ? Check : undefined,
          run: () =>
            attempt(async () => replace(e.work.id, await api.setLibrary(e.work.id, { status: s }))),
        })),
        {
          label: e.favorite ? t("manga.unfavorite") : t("manga.favorite"),
          icon: Heart,
          run: () =>
            attempt(async () => replace(e.work.id, await api.setLibrary(e.work.id, { favorite: !e.favorite }))),
        },
        // Solo por el corazon: se saca con el corazon.
        ...(e.status
          ? [
              {
                label: t("manga.removeFromLibrary"),
                icon: Trash2,
                run: () =>
                  attempt(async () => {
                    await api.removeLibrary(e.work.id);
                    replace(e.work.id, null);
                  }, t("manga.removed")),
              },
            ]
          : []),
      ],
    };
  }
</script>

<div class="view">
  <div class="page-head">
    <h1>{t("nav.library")}</h1>
    <span class="grow"></span>
    <div class="sort">
      <Select
        value={sort}
        options={[
          { value: "read", label: t("library.sort.read") },
          { value: "updated", label: t("library.sort.updated") },
          { value: "unread", label: t("library.sort.unread") },
          { value: "added", label: t("library.sort.added") },
          { value: "title", label: t("library.sort.title") },
          { value: "rating", label: t("library.sort.rating") },
        ]}
        onchange={(v) => setQuery({ tab, sort: v })}
      />
    </div>
  </div>

  <div class="chips-scroll tabs">
    {#each tabs as tb (tb.id)}
      <button class="pick" class:on={tab === tb.id} onclick={() => setQuery({ tab: tb.id, sort })}>
        {#if tb.id === "favorite"}<Heart size={14} />{/if}
        {tb.label}
        {#if entries}<span class="n">{counts[tb.id] ?? 0}</span>{/if}
      </button>
    {/each}
  </div>

  {#if shown && !shown.length}
    <div class="empty">
      <LibraryBig size={32} />
      {#if entries && !entries.length}
        <h3>{t("library.empty")}</h3>
        <p class="muted">{t("library.emptyHint")}</p>
        <button class="btn primary" onclick={() => go("/explore")}><Compass size={15} />{t("nav.explore")}</button>
      {:else}
        <h3>{t("library.emptyTab")}</h3>
      {/if}
    </div>
  {:else}
    <CoverGrid items={shown} skeletons={12}>
      {#snippet card(e: LibraryEntry, i: number)}
        <CoverCard work={e.work} {i} unread={e.unread} sub={sub(e)} onmenu={(x, y) => entryMenu(e, x, y)} />
      {/snippet}
    </CoverGrid>
  {/if}
</div>

{#if menu}<PopMenu x={menu.x} y={menu.y} items={menu.items} onclose={() => (menu = null)} />{/if}

<style>
  .sort {
    width: 200px;
  }
  .tabs {
    margin-bottom: 20px;
  }
  .n {
    font-size: 11px;
    font-weight: 700;
    opacity: 0.65;
    font-variant-numeric: tabular-nums;
  }
  .empty p {
    margin: 0;
  }
  @media (max-width: 759px) {
    .sort {
      width: 160px;
    }
  }
</style>
