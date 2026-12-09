//! Puntaje de cada manga en AniList (puntaje de 0 a 10 y cuántos lo votaron), para verlo en la
//! ficha y ordenar la biblioteca por calificación. Cuál es la obra en AniList:
//! 1. si el manga viene de MangaDex, el link a AniList de su ficha de MangaDex (exacto: los títulos
//!    romanizados no coinciden siempre, "Janbul ui Gisa" en una y "Janburui Gisa" en la otra);
//! 2. si no, se busca el título en AniList (`anilist::best_match`: igual o casi igual);
//! 3. si AniList no lo conoce (los títulos en español de los scans: "Mago Infinito"), se busca en
//!    MangaDex, que guarda los títulos en otros idiomas, y se usa su link a AniList, solo si uno
//!    de los títulos de esa obra coincide (si no, no hay puntaje: mejor nada que el de otra obra).
//!
//! Se guarda en `ratings`: 7 días si se encontró, 3 si no (las obras nuevas aparecen después).
//!
//! Se pide al abrir la ficha (`GET /api/manga/{id}/rating`) y, para lo que está en alguna
//! biblioteca, de a poco después de cada búsqueda de capítulos nuevos (`fill_library`), sin pasarse
//! del tope por minuto de AniList.
use std::time::Duration;

use axum::{extract::State, routing::get, Router};
use rusqlite::{params, Connection, OptionalExtension};
use serde::Serialize;

use crate::{
    auth::AuthUser,
    db::now_ms,
    error::{ApiError, ApiResult, Json, Path},
    library,
    state::AppState,
    suwayomi::manga_id,
};

const FOUND_TTL_MS: i64 = 7 * 24 * 3600 * 1000;
const MISSING_TTL_MS: i64 = 3 * 24 * 3600 * 1000;
const TIMEOUT: Duration = Duration::from_secs(4);
/// Cuántos se piden por pasada de fondo, y cada cuánto (AniList deja ~30 por minuto, y el tope
/// propio es 25 para todo el server: las sugerencias de la búsqueda tienen que seguir andando).
const FILL_MAX: usize = 40;
const FILL_GAP: Duration = Duration::from_secs(6);

pub fn routes() -> Router<AppState> {
    Router::new().route("/manga/{id}/rating", get(get_rating))
}

#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Rating {
    pub score: f64,
    pub votes: i64,
    pub url: String,
}

/// Lo guardado: `Some(None)` = se buscó y AniList no la conoce; `None` = nunca se buscó o venció.
fn cached(c: &Connection, work: &str) -> rusqlite::Result<Option<Option<Rating>>> {
    let row = c
        .query_row("SELECT anilist_id, score, votes, url, checked_at FROM ratings WHERE work_id = ?1", [work], |r| {
            Ok((r.get::<_, Option<i64>>(0)?, r.get::<_, Option<f64>>(1)?, r.get::<_, Option<i64>>(2)?, r.get::<_, Option<String>>(3)?, r.get::<_, i64>(4)?))
        })
        .optional()?;
    let Some((id, score, votes, url, at)) = row else { return Ok(None) };
    let found = id.is_some();
    if now_ms() - at > if found { FOUND_TTL_MS } else { MISSING_TTL_MS } {
        return Ok(None);
    }
    Ok(Some(match (score, votes, url) {
        (Some(score), Some(votes), Some(url)) if found => Some(Rating { score, votes, url }),
        _ => None,
    }))
}

fn store(c: &Connection, work: &str, r: Option<&crate::anilist::Rating>) -> rusqlite::Result<()> {
    c.execute(
        "INSERT INTO ratings (work_id, anilist_id, score, votes, url, checked_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6)
         ON CONFLICT(work_id) DO UPDATE SET anilist_id = excluded.anilist_id, score = excluded.score, votes = excluded.votes,
             url = excluded.url, checked_at = excluded.checked_at",
        params![work, r.map(|r| r.id), r.map(|r| r.score), r.map(|r| r.votes), r.map(|r| r.url.clone()), now_ms()],
    )?;
    Ok(())
}

/// El puntaje de un manga: lo guardado o, si no hay (o venció), preguntándole a AniList. Sin
/// respuesta de AniList devuelve lo viejo si había, o nada (y no guarda nada).
pub async fn rating(s: &AppState, work: &str) -> ApiResult<Option<Rating>> {
    let w = work.to_string();
    if let Some(r) = s.db.call(move |c| Ok(cached(c, &w)?)).await? {
        return Ok(r);
    }
    let w = work.to_string();
    let title: Option<String> = s.db.call(move |c| Ok(c.query_row("SELECT title FROM works WHERE id = ?1", [w], |r| r.get(0)).optional()?)).await?;
    let Some(title) = title else { return Ok(None) };
    let real_url = match manga_id(work) {
        Some(id) => s.suwa.real_url(id).await.ok().flatten(),
        None => None,
    };
    let linked = match real_url {
        Some(u) => mangadex_anilist(s, &u).await,
        None => None,
    };
    let looked = match linked {
        Some(al) => s.anilist.rating_by_id(al, TIMEOUT).await,
        None => match s.anilist.rating(&title, TIMEOUT).await {
            Some(None) => match mangadex_search(s, &title).await {
                Some(al) => s.anilist.rating_by_id(al, TIMEOUT).await,
                None => Some(None),
            },
            other => other,
        },
    };
    match looked {
        Some(found) => {
            let w = work.to_string();
            let out = found.as_ref().map(|r| Rating { score: r.score, votes: r.votes, url: r.url.clone() });
            s.db.call(move |c| Ok(store(c, &w, found.as_ref())?)).await?;
            Ok(out)
        }
        None => Ok(None),
    }
}

/// `https://mangadex.org/title/<uuid>/<slug>` → `<uuid>`.
fn mangadex_uuid(url: &str) -> Option<&str> {
    let rest = url.strip_prefix("https://mangadex.org/title/")?;
    let id = rest.split(['/', '?', '#']).next()?;
    (id.len() == 36 && id.bytes().all(|b| b.is_ascii_hexdigit() || b == b'-')).then_some(id)
}

/// Un pedido a la API de MangaDex (`path` con la query), o nada si no contesta bien a tiempo.
async fn mangadex_get(s: &AppState, path: &str) -> Option<serde_json::Value> {
    let base = s.cfg.mangadex_url.trim_end_matches('/');
    if base.is_empty() {
        return None;
    }
    let ask = async {
        let res = s
            .anilist_img
            .get(format!("{base}/{path}"))
            .header(reqwest::header::USER_AGENT, concat!("library/", env!("CARGO_PKG_VERSION")))
            .send()
            .await
            .ok()?;
        if !res.status().is_success() {
            return None;
        }
        res.json::<serde_json::Value>().await.ok()
    };
    tokio::time::timeout(TIMEOUT, ask).await.ok().flatten()
}

/// El link a AniList de una obra de MangaDex (`data.attributes` de la API).
fn anilist_link(attrs: &serde_json::Value) -> Option<i64> {
    attrs["links"]["al"].as_str()?.trim().parse::<i64>().ok().filter(|n| *n > 0)
}

/// El id de AniList de un manga de MangaDex (de los links de su ficha), o nada.
async fn mangadex_anilist(s: &AppState, url: &str) -> Option<i64> {
    let uuid = mangadex_uuid(url)?;
    let v = mangadex_get(s, &format!("manga/{uuid}")).await?;
    anilist_link(&v["data"]["attributes"])
}

/// Busca `title` en MangaDex y devuelve el link a AniList de la obra que se llama así.
async fn mangadex_search(s: &AppState, title: &str) -> Option<i64> {
    let q = url::form_urlencoded::Serializer::new(String::new()).append_pair("title", title).append_pair("limit", "5").finish();
    let v = mangadex_get(s, &format!("manga?{q}")).await?;
    pick_mangadex(title, &v)
}

/// De una búsqueda de MangaDex, el link a AniList de la obra que tiene `title` entre sus títulos
/// (el principal o los alternativos, en cualquier idioma).
fn pick_mangadex(title: &str, found: &serde_json::Value) -> Option<i64> {
    let list = found["data"].as_array()?;
    let names: Vec<Vec<String>> = list
        .iter()
        .map(|m| {
            let a = &m["attributes"];
            let main = a["title"].as_object().into_iter().flat_map(|o| o.values());
            let alt = a["altTitles"].as_array().into_iter().flatten().filter_map(|t| t.as_object()).flat_map(|o| o.values());
            main.chain(alt).filter_map(|v| v.as_str().map(str::to_string)).collect()
        })
        .collect();
    let i = crate::anilist::best_match(title, &names)?;
    anilist_link(&list[i]["attributes"])
}

async fn get_rating(State(s): State<AppState>, _u: AuthUser, Path(id): Path<String>) -> ApiResult<Json<Option<Rating>>> {
    if manga_id(&id).is_none() {
        return Err(ApiError::not_found("Not found"));
    }
    library::ensure_card(&s, &id).await?;
    Ok(Json(rating(&s, &id).await?))
}

/// Los mangas de las bibliotecas que todavía no tienen puntaje (o venció), de a uno y espaciados.
pub async fn fill_library(s: &AppState) {
    let due = s
        .db
        .call(|c| {
            let now = now_ms();
            let mut st = c.prepare(
                "SELECT DISTINCT l.work_id FROM library l JOIN works w ON w.id = l.work_id
                 LEFT JOIN ratings r ON r.work_id = l.work_id
                 WHERE l.work_id LIKE 's%'
                   AND (r.work_id IS NULL OR r.checked_at < CASE WHEN r.anilist_id IS NULL THEN ?1 ELSE ?2 END)
                 LIMIT ?3",
            )?;
            let v = st
                .query_map(params![now - MISSING_TTL_MS, now - FOUND_TTL_MS, FILL_MAX as i64], |r| r.get::<_, String>(0))?
                .collect::<Result<Vec<_>, _>>()?;
            Ok(v)
        })
        .await;
    let works = match due {
        Ok(v) => v,
        Err(e) => return tracing::warn!("puntajes: no se pudo leer la biblioteca: {}", e.message),
    };
    let mut found = 0;
    for (i, w) in works.iter().enumerate() {
        if i > 0 {
            tokio::time::sleep(FILL_GAP).await;
        }
        match rating(s, w).await {
            Ok(Some(_)) => found += 1,
            Ok(None) => {}
            Err(e) => tracing::debug!("puntajes: {w}: {}", e.message),
        }
    }
    if !works.is_empty() {
        tracing::info!("puntajes: {found}/{} con puntaje de AniList", works.len());
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::Db;

    #[test]
    fn mangadex_search_needs_a_matching_title() {
        let found = serde_json::json!({ "data": [
            { "attributes": { "title": { "ja-ro": "Futsutsukana Akujo de wa Gozaimasu ga" }, "altTitles": [{ "en": "Though I Am an Inept Villainess" }], "links": { "al": "128807" } } },
            { "attributes": { "title": { "ko-ro": "Muhanui Mabeopsa" }, "altTitles": [{ "en": "Infinite Mage" }, { "es-la": "Mago Infinito" }], "links": { "al": "159930" } } },
            { "attributes": { "title": { "en": "Sin link" }, "altTitles": [], "links": null } }
        ] });
        assert_eq!(pick_mangadex("Mago Infinito", &found), Some(159930));
        assert_eq!(pick_mangadex("La Leyenda de la Hoja del Norte", &found), None);
        assert_eq!(pick_mangadex("Sin link", &found), None);
    }

    #[test]
    fn mangadex_links() {
        assert_eq!(mangadex_uuid("https://mangadex.org/title/5ff9e370-a993-4f3b-9e70-750c3a098fc5/janbul-ui-gisa"), Some("5ff9e370-a993-4f3b-9e70-750c3a098fc5"));
        assert_eq!(mangadex_uuid("https://mangadex.org/title/5ff9e370-a993-4f3b-9e70-750c3a098fc5"), Some("5ff9e370-a993-4f3b-9e70-750c3a098fc5"));
        assert_eq!(mangadex_uuid("https://mangadex.org/title/../../x"), None);
        assert_eq!(mangadex_uuid("https://evil.example/title/5ff9e370-a993-4f3b-9e70-750c3a098fc5"), None);
    }

    #[tokio::test]
    async fn caches_found_and_missing() {
        let db = Db::open_in_memory().unwrap();
        db.call(|c| {
            let r = crate::anilist::Rating { id: 7, score: 8.6, votes: 34885, url: "https://anilist.co/manga/7".into() };
            store(c, "s1", Some(&r))?;
            store(c, "s2", None)?;
            assert_eq!(cached(c, "s1")?, Some(Some(Rating { score: 8.6, votes: 34885, url: "https://anilist.co/manga/7".into() })));
            assert_eq!(cached(c, "s2")?, Some(None));
            assert_eq!(cached(c, "s3")?, None);
            // Vencido: se vuelve a buscar.
            c.execute("UPDATE ratings SET checked_at = 0 WHERE work_id = 's2'", [])?;
            assert_eq!(cached(c, "s2")?, None);
            Ok(())
        })
        .await
        .unwrap();
    }
}
