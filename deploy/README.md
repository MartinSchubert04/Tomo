# Deploying

Two containers from `deploy/docker-compose.yml`:

| Container | What | Port |
|---|---|---|
| `library` | API + web interface (Rust binary + the built UI) | `0.0.0.0:7710` (IPv4): the home network `http://<server ip>:7710` and the tailnet `http://mrtn-server:7710`; plus `https://mrtn-server.<tailnet>.ts.net:7711` (`tailscale serve --https=7711`, for installing the PWA) |
| `library-suwayomi` | Suwayomi-Server: runs the manga extensions (scrapers) | `4567` inside the compose network only (it has no auth) |
| `library-flaresolverr` | FlareSolverr: solves Cloudflare challenges for the sources behind it | `8191` inside the compose network only |

Data lives next to the compose file: `deploy/data/library/` (SQLite `library.db`, uploaded books
under `books/`, covers under `covers/`) and `deploy/data/suwayomi/` (Suwayomi's database,
installed extensions, its thumbnail cache). Both owned by uid 1000. Back them up with Kopia like
the rest of the server.

**On MRTN-SERVER `deploy/data` is a symlink to `/mnt/data/library`**, on its own 95 GB partition
(`nvme0n1p8`, ext4, mounted by `/etc/fstab` with `nofail`), so books and Suwayomi never fill `/`.
`deploy.sh` and compose follow the symlink; don't replace it with a real folder.

## First time and updates

```bash
mkdir -p ~/Projects && cd ~/Projects
git clone https://github.com/MartinSchubert04/Tomo.git
LIBRARY_ADMIN_USER=martin ./Tomo/deploy/deploy.sh   # the name is optional (default "admin")
```

`deploy.sh` (run it again for every update):

1. `git pull --ff-only`.
2. Creates `deploy/data/*` and gives them to uid 1000.
3. If `deploy/.env` doesn't exist, creates it from `.env.example` with a **random admin password
   shown only once**. An existing `.env` is never touched.
4. Pulls the latest Suwayomi image and runs `docker compose up -d --build`.
5. Waits for the healthcheck (`library health` → `GET /api/health`).
6. Publishes https on the tailnet (once): `tailscale serve --bg --https=7711 http://127.0.0.1:7710`
   (→ `https://mrtn-server.<tailnet>.ts.net:7711`, a secure context for the PWA). The http port
   7710 is published by Docker on every IPv4 interface, so it needs no `tailscale serve`; before
   `docker compose up` the script removes the old `tailscale serve --tcp=7710` (up to 0.5.0), which
   held the port on the Tailscale IP. Not bound to the LAN IP itself: it comes from DHCP, and if it
   changed Docker couldn't start the container. Reserve it in the router so the phone's saved
   address keeps working.

## Books: inbox folder and catalogs

- **Inbox folder.** Anything dropped in `deploy/data/library/inbox/` — on MRTN-SERVER that's
  **`/mnt/data/library/library/inbox`** — is imported into Books within ~30 s (EPUB, PDF, CBZ,
  MOBI, AZW3, FB2, TXT), with series, cover and author. Files that fail go to `inbox/failed/` with a
  `.error.txt`. The folder is owned by uid 1000 (same as `tincho`), so a Syncthing folder pointed
  there works as is (like the music sync): a PC folder → the server's inbox. Admin → Catálogos
  shows what's waiting and what failed, and has "Check now".
- **Catalogs.** Free and legal libraries only (Elejandría, textos.info, Internet Archive's public
  domain, Gutenberg off by default; see `docs/API.md`). Switch them off with an empty
  `LIBRARY_*_URL` in `deploy/.env`, or from Admin → Catálogos; admins can add any OPDS catalog.
- **Open Library** fills missing metadata after an import (`LIBRARY_OPENLIBRARY_URL`, empty = off).

## Sources (extensions)

On start the app adds `LIBRARY_EXTENSION_REPO` (Keiyoushi by default) to Suwayomi if it has no
repo. Installing sources is done from the app: **Admin → Fuentes** (filter "Español", Install).
Suwayomi itself is never exposed; for debugging:

```bash
docker compose exec library sh -c 'wget -qO- --post-data "{\"query\":\"{aboutServer{version}}\"}" \
  --header content-type:application/json http://suwayomi:4567/api/graphql'
```

## Cloudflare sources

Some sources sit behind Cloudflare ("Cloudflare bypass currently disabled"). Suwayomi solves those
through FlareSolverr; its settings `flareSolverrEnabled: true` and
`flareSolverrUrl: http://flaresolverr:8191` were set once with a `setSettings` GraphQL mutation and
live in Suwayomi's data.

## Resources

- `library`: ~20 MB RAM idle, capped at 512 MB.
- `library-suwayomi`: JVM with `-Xmx768m`, capped at 1.28 GB. Its image cache lives in
  `data/suwayomi`; the app asks it to keep it small (see `backend/server/src/suwayomi.rs`).

## Ports taken on MRTN-SERVER

22, 53, 443, 1883, 3000, 4000, 4517, 5678, 6052, 6080, 7700, 7790, 8080, 8090, 8123, 8443, 8765,
8766, 8787, 8788, 10200, 10300, 11987, 42069, 51515, 61208. This app uses 7710 and 7711.
