# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

**Kavach** (कवच, Sanskrit for *shield*) is a local-first personal password manager. A single `java -jar kavach.jar` launches both the Spring Boot backend and serves the React frontend as static files. All data stays on disk — no cloud, no external services.

## Build & Run

```bash
# Full build (produces kavach.jar with frontend bundled)
mvn clean package

# Native app-image installer (run from project root -- builds frontend first, then packages)
# Output: dist/Kavach/Kavach.exe (Windows)
mvn clean install -P native-installer

# Backend only (dev mode)
mvn spring-boot:run -pl kavach-backend

# Frontend dev server (with proxy to https://localhost:8080)
cd kavach-frontend && npm run dev

# Run tests — backend
mvn test -pl kavach-backend

# Run tests — single backend test class
mvn test -pl kavach-backend -Dtest=CredentialServiceTest

# Run tests — frontend
cd kavach-frontend && npm test

# Run a single frontend test file
cd kavach-frontend && npx vitest run src/hooks/useOtpFlow.test.ts

# Regenerate the README screenshots (Playwright; needs kavach-backend/target/kavach.jar and
# Java 25 via KAVACH_JAVA_HOME or JAVA_HOME). Runs the jar on a throwaway vault in the OS temp
# dir, seeded with demo data (kavach-frontend/e2e/support/seed.ts); never touches ~/.kavach.
cd kavach-frontend && npm run screenshots
```

The backend needs Java 25 (Spring Boot 4.1.3). The Maven build downloads Node v24.22.3 into
`kavach-frontend/node/`; after changing `nodeVersion`, delete that directory before the next
build (see the comment in `kavach-frontend/pom.xml`).

CI (`.github/workflows/ci.yml`) runs `mvn -B clean verify` on every PR and push to `main`.

Each profile is a separate vault in `~/.kavach/profiles/<name>/` (the data dir; `~/.kavach`
itself holds only the shared TLS cert `kavach.p12` + `tls.key`, and `tls.lock`). `main()` runs
`ProfileSelection`: an explicit `-Dkavach.data.dir` (tests, e2e, dev) is used as-is with no
profile; else `--profile=<name>` (must exist), `--new-profile=<name>` (creates), or the Swing
picker (`ProfilePicker`) when interactive; non-interactive with neither flag exits 1. No
"default" profile, no migration: old vault files directly in `~/.kavach` are ignored, never
deleted. See docs/ARCHITECTURE.md s11.
`PortSelector` tries `kavach.preferred-port` (the profile's `port` in `profile.properties`),
then 8080, 8090 ... 8190 (12 ports), then an OS-assigned port, and writes the bound URL to
`<kavach.data.dir>/kavach.port` (deleted on exit).
`main()` also logs to `<kavach.data.dir>/logs/kavach.log` (10 MB x 7 days; `Kavach.exe` has no
console) and appends failures that happen before Spring starts there (`StartupFailureLog`). Start-up
experience (`com.kavach.desktop`): `main()` takes an OS file lock on `<data dir>/kavach.lock`
(`InstanceLock`) so only one Kavach runs per data directory (one process per profile); a second launch reads `kavach.port`,
opens the browser there and exits 0 without starting Spring (if the first instance is still
starting it waits up to 30 s for the port file, then exits 1). The browser is opened at
`https://kavach.localhost:<port>` (browsers resolve `*.localhost` to loopback); the cert's CN is
`kavach.localhost` and its SANs are kavach.localhost, localhost, 127.0.0.1, ::1; an old CN-only
cert is renewed once at startup (`CertificateService`, keeping `tls.key`). `kavach.port` keeps
`127.0.0.1` for scripts.
Task Manager shows two `Kavach.exe` processes per running Kavach: the jpackage launcher and
its child JVM, which is the one listening. Once the server is listening, `DesktopIntegration` opens the default browser and
adds a system tray icon (Open Kavach / Lock vault / Switch profile... / Exit, tooltip
"Kavach - <profile>"; Switch profile starts another process via `ProfileLauncher`; Lock goes through `AuthService.logout`,
Exit closes the context so `@PreDestroy` runs). `main()` turns `java.awt.headless` off only when
`GraphicsEnvironment.isHeadless()` is false; with no desktop the browser and tray are skipped
quietly. `kavach.open-browser=false` disables both (set in `application-test.properties` and the
Playwright harness). The tray image is `src/main/resources/tray-icon.png`, copied from the 32 px
favicon by `scripts/icons/generate.mjs`. `start.bat` / `start.sh` only run the jar. The app also backs up `kavach.db` (SQLite `VACUUM INTO`, newest 5 kept) to the user-chosen destination on startup and on "Back up now"; the launchers do no backup.

## Contributing Workflow

Every change goes on a branch and lands via pull request. Do not commit directly to
`main`, including for one-file or config-only changes.

```bash
git checkout -b <topic>
# make changes, then verify before committing
mvn test -pl kavach-backend
cd kavach-frontend && npm run test:run && npm run build

git add <files>
git commit -m "..."
git push -u origin <topic>
gh pr create --fill
```

Verify before committing, not after. Only the merge to `main` is done by the repo owner.

## Releasing

Releases are built by `.github/workflows/release.yml`, triggered by a `vX.Y.Z` tag.
Tags are the one thing pushed to `main` directly - a tag is not a change to the tree.

1. In a PR, bump the version in all five places (guarded by
   `kavach-backend/src/test/java/com/kavach/VersionConsistencyTest.java`): root `pom.xml`
   `<version>`, the `<parent><version>` in both child poms, and `"version"` in
   `kavach-frontend/package.json` and `package-lock.json`. jpackage's `--app-version` uses
   `${project.version}`.
2. Merge the PR, then tag main and push the tag:

   ```bash
   git checkout main && git pull
   git tag vX.Y.Z
   git push origin vX.Y.Z
   ```

3. The workflow checks the tag is on `main` and equals the root pom version, reruns all
   tests, builds the Windows app-image on the latest Temurin 25, and creates a **draft**
   GitHub release with `Kavach-vX.Y.Z-windows-x64.zip`, `kavach-vX.Y.Z.jar` and
   `SHA256SUMS.txt`.
4. Download and test the draft, then click Publish. Drafts are invisible to the in-app
   update check (it reads `releases/latest`), so users see a release only once published.
   The workflow's notes are only the download lines and GitHub's PR list: add a user-facing
   "What's new" section at the top first. Edit the notes in the web UI. In v1.6.0 a body-only
   API PATCH of the draft left the published release on a placeholder `untagged-...` tag, and
   the update check could not parse it. It was fixed with
   `gh api -X PATCH repos/IPerception/kavach-vault/releases/<id> -f tag_name=vX.Y.Z`.
   After publishing, check that
   `gh api repos/IPerception/kavach-vault/releases/latest --jq .tag_name` prints `vX.Y.Z`.

A Java security refresh is just a new patch tag: setup-java runs with `check-latest`, so the
workflow always bundles the newest Temurin 25 patch and nothing needs installing locally.
`.github/workflows/java-patch-reminder.yml` checks weekly and opens an issue when Adoptium
has a newer Temurin 25 than the latest release bundles.

Notes:
- Do not build or zip releases by hand any more; use the workflow.
- Local `mvn clean install -P native-installer` still produces `dist/Kavach/` for testing;
  `dist/` is gitignored. `clean` does not remove it and jpackage refuses an existing
  `dist/Kavach`, so delete that folder first (Exit any Kavach running from it).
- WiX 3.x is installed at C:\Program Files (x86)\WiX Toolset v3.14\bin -- add to PATH to build .exe installers
- .exe installer format is blocked by Windows Smart App Control; use app-image (default) for distribution

Swagger UI available at `https://localhost:8080/swagger-ui.html` during development.

## Architecture

### Module Layout (Maven multi-module)

```
kavach-backend/   -- Spring Boot 4.x, Java 25
kavach-frontend/  -- React 19 + TypeScript + Vite
```

The React build output is copied into `kavach-backend/src/main/resources/static/` so both run on the same origin (no CORS in production).

### Backend Layer Order

```
Controller → Service → Repository (JPA)
              ↓
           EncryptionService (Facade)
              ↓
           KeyDerivationService + SessionKeyStore
```

- Controllers delegate immediately to `@Service` classes — no business logic in controllers.
- All DB access goes through Spring Data JPA repositories — no raw SQL in service layer.
- `EncryptionService` is a facade; callers never use `Cipher` directly.

### Encryption Key Hierarchy

```
Master Password + Salt → PBKDF2WithHmacSHA256 (600k iterations) → Master Key (in-memory only)
Master Key + IV₁ → AES-256-GCM → encrypts per-credential DEK (stored in DB)
DEK + IV₂ → AES-256-GCM → encrypts actual password (stored in DB)
```

`SessionKeyStore` holds the master key in memory as `byte[]` and zeros it on logout, lock, or application shutdown (`@PreDestroy` on `SessionKeyStore`, which runs on tray Exit and on a normal JVM exit; a hard kill cannot run any code). **Never use `String` for secrets** — always `char[]`/`byte[]`, zeroed after use.

### Auth & Session

- JWT issued as `httpOnly`, `SameSite=Strict`, `Secure` cookie — never `localStorage`.
- JWT lifetime: **10 minutes** (matches the auto-lock timer to avoid expiry mismatches).
- The JWT carries a per-unlock session id (`sid`) checked against `SessionKeyStore` by `JwtAuthFilter`; lock, logout and restart revoke it immediately (the filter then clears the cookie), and master-password change keeps it. One active unlock at a time: a new login invalidates tokens from earlier logins.
- Algorithm pinned to `HS256` via JJWT explicit selection.
- Spring Security filter chain: `SecurityHeadersFilter` → `RateLimitFilter` (Bucket4j) → `JwtAuthFilter` → controller.
- Public routes: `/api/auth/login`, `/register`, `/logout`, `/status` (plus Swagger). Everything
  else under `/api/**`, including `/api/auth/totp/*` and change-password, requires a valid JWT.
- Login rate limit: 5 login POSTs per IP per 15 minutes, counted whether or not they succeed
  (`RateLimitFilter`, Bucket4j, in-memory; `kavach.ratelimit.login.capacity`). Code-gated POSTs
  (reveal, export, document content/download): 10 per IP per minute.

### TOTP Reveal Flow

1. User sets up TOTP during the setup wizard: `POST /api/auth/totp/setup` returns a QR code URI; `POST /api/auth/totp/confirm` validates the first code and stores the encrypted TOTP secret on `vault_user.totp_secret_encrypted`.
2. `POST /api/credentials/{id}/reveal` — user submits the current 6-digit TOTP code from their authenticator app; `TotpService.isValidCode()` decrypts the stored secret and validates via the samstevens TOTP library (30-second window); on success, decrypts and returns the password.
3. Frontend auto-vanishes the password after 60s; clipboard auto-clears after 30s.
4. Codes are single-use: a code is accepted only if its time step is newer than the last accepted one for that user (`TotpService`, in memory). A per-user failed-code limit also applies (5 failures in 5 minutes -> 429 until the window passes), on top of the per-IP filter limit.

### Audit Logging

Uses Spring's `ApplicationEventPublisher` (Observer pattern). Services publish one event type, `AuditEvent` carrying an `AuditAction`; `AuditLogListener` (a plain `@EventListener`, not async) writes to `audit_log` inside the caller's transaction. Never inline audit writes in service methods.

### Frontend State

```typescript
// Zustand store - auth/lock state and UI preference only
{ status: 'loading' | 'locked' | 'unlocked' | 'setup', lastActivity: number, colorMode: 'light' | 'dark' }
```

TanStack Query handles all API server state (caching, loading, error, background refetch). React Hook Form + Zod for forms, with matching Bean Validation on the backend.

## Key Patterns & Conventions

### Backend

| Pattern | Application |
|---------|-------------|
| Repository | All DB access via Spring Data JPA repos |
| Service Layer | Business logic only in `@Service`; controllers delegate immediately |
| Facade | `EncryptionService` hides raw crypto APIs |
| Strategy | `TotpProvider` behind `TotpService` (the old `NotificationStrategy` / email classes are unused legacy, roadmap item 3) |
| Observer | Spring `ApplicationEventPublisher` for audit events |
| Builder | All DTOs use Lombok `@Builder` |

### Frontend

| Pattern | Application |
|---------|-------------|
| Container/Presentational | Screens fetch with TanStack Query and pass data to presentational components (no `*Container` / `*View` naming) |
| Custom Hooks | `useInactivityWatcher`, `useOtpFlow`, `useClipboard`, `usePasswordGenerator` |
| Composition | Radix-based parts in `components/ui/Dialog.tsx`; `OtpModal` is one component built on them |

### API Error Responses

All errors return RFC 7807 `ProblemDetail` from `GlobalExceptionHandler` (`@ControllerAdvice`). Handle `DataIntegrityViolationException` (duplicate purpose) as `409 Conflict`.

## Database

SQLite (`kavach.db`) with WAL mode (`PRAGMA journal_mode=WAL`) enabled at init to prevent read/write locking. Schema versioned with Liquibase.

Tables: `vault_user`, `credential`, `document`, `audit_log`, `app_config`.
Item titles, usernames, URLs, notes and tags are encrypted per item (`credential.details_encrypted`,
under the item DEK); duplicate titles are refused via `credential.title_mac` (docs/ENCRYPTION.md
"Item text"). `credential_plain` holds pre-1.9.0 text only until the first unlock converts it.

Encrypted document files live beside the database in
`~/.kavach/profiles/<name>/documents/<fileId>.kvdoc` (orphans quarantined in
`documents/orphaned/`); backups go to `<destination>/<profile>/` (owner marker
`kavach-vault-id.txt`, refuses a folder owned by another vault) and mirror documents to
`<destination>/<profile>/kavach-documents/`. See docs/ARCHITECTURE.md s10, docs/ENCRYPTION.md and
docs/BACKUP.md (full-restore procedure).

`app_config` exists (entity, repository, Liquibase table) but no code reads or writes it; the SMTP settings it was meant for were never wired up.

## Security Constraints

- OWASP Dependency-Check is NOT yet in the Maven build (no pom contains it). Planned as a follow-up, gated to fail on CVSS >= 7.
- Secrets (`byte[]`/`char[]`) must be zeroed after use — verify `SessionKeyStore.clear()` is called on every exit path (logout, lock, shutdown hook).
- TOTP validation uses the samstevens library via `TotpService.isValidCode()` — never compare TOTP codes with `String.equals()`.
- Every value encrypted directly under the master key must be re-wrapped in `AuthService.changePassword`, in one `@Transactional` unit: credential DEKs, document DEKs, `vault_user.totp_secret_encrypted`, `vault_user.title_key_encrypted` (item text is under the item DEKs, so it is not re-wrapped). A feature that adds another such value must re-wrap it there and extend the real-crypto test. The method holds the `MasterKeyLock` write lock (taken before the transaction); uploads, renames and credential create/update hold the read lock.
- Security headers set by `SecurityHeadersFilter`: `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Cache-Control: no-store` (every response: the browser's disk cache would otherwise keep item lists in plain text), `CSP: default-src 'self'; style-src 'self' 'nonce-<per-request>'; img-src 'self' blob:; object-src 'none'; connect-src 'self' https://api.github.com`
  (the GitHub entry is for the update check only; never add `unsafe-eval`/`unsafe-inline`/
  `wasm-unsafe-eval`). `img-src blob:` is for the document image viewer and `object-src 'none'`
  blocks plugins; the pdf.js worker is a same-origin file under `/pdfjs/` (copied by
  `kavach-frontend/scripts/copy-pdfjs-assets.mjs`), covered by `default-src 'self'`, so there is
  no `worker-src`. pdf.js runs with `useWasm:false` and `disableFontFace:true`.
  The style nonce exists because Radix dialogs lock scrolling via react-remove-scroll-bar,
  which injects a `<style>` tag at runtime. `SpaController` serves index.html itself and
  replaces `__CSP_NONCE__` in its `csp-nonce` meta tag; `src/cspNonce.ts` hands it to
  `get-nonce`. Scripts get no nonce (`'self'` only). Zod runs with
  `jitless` (`src/zodConfig.ts`) so its eval probe does not trip the CSP.
- Dependabot owns dependency versions declared in a manifest. It does NOT own Spring Boot
  BOM property overrides in the root `pom.xml` - those are maintained by hand. Read the
  comment above any such override before touching it, and re-check every one when upgrading
  Spring Boot. (The old `commons-lang3` pin was removed because the Boot 4.1.3 BOM manages
  3.20.0.)

## Testing Rule

Every phase ships with its tests. No deferred testing. Backend: JUnit 5 + Mockito + MockMvc. Frontend: Vitest + Testing Library.

## Completed Features

Current release: **v1.9.2**.

### Released in v1.0.0 - v1.1.0

- **Distribution Landing Page** -- GitHub Pages site at docs/index.html. Released in v1.0.0; restyled
  after v1.5.0 to the app's brand: plain HTML + `docs/assets/site.css` (no CDN), the app's fonts in
  `docs/assets/fonts/`, brand images in `docs/assets/brand/` (copied there by
  `scripts/icons/generate.mjs`) and the README screenshots.
- **Backup to User-Chosen Location** -- BackupService + BackupController + Settings modal. Destination stored in ~/.kavach/backup-destination.txt. Released in v1.1.0.
- **Localhost HTTPS** -- Self-signed PKCS12 cert generated on first launch via Bouncy Castle, stored in ~/.kavach/kavach.p12. Password unique per install (timestamp-based) stored in ~/.kavach/tls.key. SslPropertyCleaner wipes SSL system properties after Tomcat starts. Released in v1.1.0.

### Released in v1.2.0

- **Credential tags** -- `TagInput.tsx`, filter bar on the dashboard.
- **Secure notes** -- note-type credentials with their own add/edit screens.
- **Favourites** -- star toggle, `PUT /api/credentials/{id}/favourite`.
- **Password generator presets** -- `PasswordGenerator.tsx` + `usePasswordGenerator`.
- **Password strength meter** -- `PasswordStrengthMeter.tsx`.
- **Breach check** -- `HibpService` (HaveIBeenPwned k-anonymity range API).
- **Password expiry reminders** -- `ExpiryBanner.tsx` + `useExpiryCheck`.
- **Light/dark mode toggle**.
- **Update notification** -- `useUpdateCheck.ts`. Shipped as an automatic banner on load,
  but the CSP blocked the request so it never worked in the packaged app. Replaced
  2026-11-24 by a manual "Check for updates" button in Settings (`UpdateCheck.tsx`):
  local-first, so GitHub is contacted only on click. Notification only, no auto-install.
- **TOTP reveal flow** -- replaced the email OTP reveal with an authenticator app. See
  the TOTP Reveal Flow section above.

### Released in v1.3.0

- **CSV import** -- `CsvImportService` + `POST /api/credentials/import-csv`. Chrome,
  LastPass and Bitwarden formats.
- **Keyboard shortcuts** -- Ctrl+K search, N new credential, Escape clear search.
- **Light mode contrast fix** -- all five themes shift their palette darker in light mode.
- **Theme-aware note icons** and consistent Add/Edit form headers.
- **Frontend tests wired into the Maven build** (`vitest --run`).

### Released in v1.3.1

Maintenance and security release; no new features.

- **Liquibase analytics disabled** -- Liquibase OSS >= 4.30 phoned home on every
  startup by default. Static block in `KavachApplication`, guarded by
  `LiquibaseAnalyticsDisabledTest`.
- **Spring Boot 4.1.3 + Java 25** -- Boot 3.5 / Spring 6.2 left OSS support on
  2026-06-30. Liquibase 5 (FSL-1.1-ALv2, see `THIRD-PARTY-NOTICES.md`), Jackson 3,
  Hibernate 7, Tomcat 11. The bundled runtime is an explicit 34-module jlink image.
- **Version drift fixed** -- v1.3.0 shipped with package.json and the child-pom parents
  at 1.2.0, so its update banner always offered 1.3.0. `VersionConsistencyTest` now
  fails the build if the five version spots disagree.
- **Frontend** -- Tailwind 4 (compat mode), React 19.3, Vite 8, Vitest 5; Node 24 in the
  Maven build; all npm advisories cleared.
- **CI and releases** -- `.github/workflows/ci.yml` builds and tests every PR;
  `.github/workflows/release.yml` drafts a release from a `vX.Y.Z` tag.

### Released in v1.3.2

Maintenance release; no new features.

- **Spring Boot 4.2.0** -- Spring Framework 7.1, Spring Security 7.2, Logback 1.6.
  Smoke-tested against a copy of an existing vault: Liquibase changelog unchanged.
- **Bundled runtime Temurin 25.0.5.1** -- the first release built with setup-java
  `check-latest`; v1.3.1 had shipped 25.0.5 from the runner's preinstalled JDK. Raised by
  the Java patch reminder (issue #37).

### Released in v1.4.0

The UI redesign ("D. Combo": approved canvas https://claude.ai/artifact/DandMh9VcbAAHo1xnC659M,
local source `docs/notes/redesign-canvas/project/`, plan `docs/notes/redesign-plan.md`).

- **Design tokens** -- one light/dark token sheet with one gold accent (navy secondary),
  IBM Plex Sans/Mono + Fraunces bundled locally (#42, #52). See docs/ARCHITECTURE.md s8.
- **Brand** -- flat SVG shield mark, favicon, `Kavach.exe` icon (#44, #45); sidebar
  wordmark with "Personal Password Manager"; gold banner on the lock screen and setup
  wizard (#54). Images generated by `scripts/icons/generate.mjs`.
- **Sidebar shell + status bar** (#46); forms, Audit log and Health restyled, Delete moved
  to the Edit screens (#48); Settings on accessible dialogs (#50).
- **Dashboard** -- summary strip, favourites strip, filter chips, rows with website /
  strength / tag chips and password age; per-row strength comes from the Health endpoint
  (docs/ARCHITECTURE.md s9) (#51).
- **New item / Edit as dialogs** over the current screen, route-backed (`lib/itemRoutes.ts`);
  "+ New item" in the sidebar, `N` on every screen (#53).
- **Password age = password changes only** -- `credential.password_changed_at`
  (changeset 012), set only when the password itself changes (#47).
- **Clipboard clear fixed** -- the 30 s clear never worked (Firefox needs a user gesture,
  Chromium needs focus); now retried on the next click/key/focus in Kavach (#51).
- **CSP style nonce** for the Radix dialog scroll lock (#49).

Known gap: the setup wizard was not checked visually before release (covered by
SetupWizard.test); check it with a throwaway DB
(`--spring.datasource.url=jdbc:sqlite:C:/temp/x.db`).

### Released in v1.4.1

Maintenance and security release; no new features. Groundwork for encrypted documents.

- **Backups hardened** (#60) -- SQLite `VACUUM INTO` (consistent with un-checkpointed WAL),
  written as `.part` and renamed; the newest 5 `kavach-backup-*.db` are kept in the
  destination. **On upgrade the first backup deletes older `kavach-backup-*.db` beyond the
  newest 5** (other files are never touched). The launchers no longer back up (they copied
  the wrong path). `foreign_keys` and `secure_delete` now apply to every DB connection
  (`foreign_keys` was lost when Hikari replaced the connection after 30 min). Uploads capped
  at 50 MB and kept in memory; packaged heap raised to `-Xmx512m`.
- **TOTP reveals failed after a master-password change** (#61) -- the TOTP secret is
  encrypted under the master key but was not re-wrapped; broken since v1.2.0. Guarded by a
  real-crypto test.
- **CSV import never worked in a packaged build** (#62) -- the axios client forced
  `Content-Type: application/json`, turning file uploads into `{}` (415); broken since
  v1.3.0. Guarded by a test that runs the real axios pipeline.
- **Locking now revokes the session token** (#63) -- the JWT carries a per-unlock session id;
  lock, logout and restart end it at once, and a new login ends earlier sessions.

### Released in v1.5.0

**Encrypted documents (PDFs and images)** -- owner request 2026-11-25; design and decisions in
`docs/notes/documents-plan.md`. Backend #65, frontend #66 (storage groundwork #60 in v1.4.1).
See docs/ARCHITECTURE.md s10, docs/ENCRYPTION.md, docs/BACKUP.md.

- **Storage** -- per-document DEK (AES-256-GCM) wrapped by the master key, title encrypted
  under it; content as `~/.kavach/documents/<32hex>.kvdoc`, never plaintext on disk.
  PDF, PNG, JPEG, GIF, WebP only (magic bytes), 50 MB. `document` table, changeset 013.
  Startup moves stray files to `documents/orphaned/` and flags rows whose file is missing.
- **Viewing** -- needs a TOTP code, like a reveal. pdf.js (same-origin worker under
  `/pdfjs/`) and images via `blob:` URLs; CSP gained `img-src 'self' blob:` and
  `object-src 'none'`. Download also needs a code.
- **Backups** -- document files mirrored to `<destination>/kavach-documents/`, pruned only
  when no kept backup DB references them; a missing document can be restored from there.
- **Single-use TOTP codes** -- last accepted time step per user; 5 failures in 5 min -> 429;
  a reused code is `CODE_ALREADY_USED` (401).
- **`MasterKeyLock`** -- password change vs uploads, renames, credential writes, TOTP setup.
- **Remembered username per vault** -- `/api/auth/status` returns a non-secret `vaultId`.
- **Backup dialog** -- shows the saved folder and last backup time; "Back up now" saves a
  typed path first; "Turn off backups" (with confirmation) replaced Clear; server reasons shown.

### Released in v1.6.0

**Start-up experience** (#73) -- owner request 2026-12-04. See the Build & Run section above.

- **`Kavach.exe` has no console window** (`--win-console` dropped). The log goes to
  `<data dir>/logs/kavach.log` (10 MB x 7 days); failures before Spring starts are appended there
  too (`StartupFailureLog`).
- **Browser opens on start** at `https://localhost:<port>`; **tray icon** with Open Kavach /
  Lock vault / Exit (Exit closes the context so `@PreDestroy` runs).
- **One Kavach per data folder** (`InstanceLock`, `<data dir>/kavach.lock`): a second launch
  opens the browser at the running one (waiting up to 30 s if it is still starting) and exits.
  Before, a second launch started a second server on the same database.
- **`kavach.port` moved into the data folder**; `start.bat` / `start.sh` just run the jar (they
  had opened `http://127.0.0.1:https://...`).
- **Vault key zeroed on shutdown** (`@PreDestroy` on `SessionKeyStore`); only lock and logout
  had cleared it.
- Also since v1.5.0: `scripts/backup-kavach.ps1` includes encrypted documents (#71); landing page
  restyled in the app's brand with screenshots (#72); README screenshots via Playwright (#70).

### Released in v1.7.0

**Profiles** -- separate vaults per person on one computer (owner request 2026-12-04). Backend
#76, desktop #77, frontend and docs #78. Design: `docs/notes/profiles-plan.md`;
docs/ARCHITECTURE.md s11, docs/BACKUP.md.

- **Layout** -- one data folder per profile, `~/.kavach/profiles/<name>/`, each a complete
  vault (own master password, authenticator, keys, documents, backups, port, log). Name rule
  `^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$`, unique ignoring case, Windows reserved names refused
  (`Profiles`).
- **No default profile, no migration** (owner decision): old vault files directly in
  `~/.kavach` are ignored and left untouched; upgrading users start with no profiles and
  create one in the picker / setup wizard. Rename and delete are
  deferred: delete = remove the profile folder by hand while that profile is closed.
- **Launch** -- picker on every launch without `--profile`; `--profile=<name>`,
  `--new-profile=<name>`; tray "Switch profile..." (`ProfileSelection`, `ProfilePicker`,
  `ProfileLauncher`). One process per profile; shared TLS cert in `~/.kavach` created under
  `tls.lock`.
- **Ports** -- `kavach.preferred-port`, then 8080..8190 step 10, then OS-assigned; `kavach.port`
  written from the bound port (#76).
- **Cookie** -- `kavach-token-<lower-cased profile>`; the filter reads and clears only its own.
  Not the security boundary: per-process signing key and `sid` are (#76).
- **Backups** -- `<destination>/<profile>/` with owner marker `kavach-vault-id.txt`; a folder
  owned by another vault (for example after a vault reset) is refused. `GET /api/backup`
  returns `folder`. `scripts/backup-kavach.ps1 -Profile <name>`.
- **Frontend (#78)** -- `/api/auth/status` returns `profile`; profile chip on the lock
  screen, profile in the status bar, `document.title` "Kavach - <name>"; expiry-reminder
  localStorage settings keyed by vaultId; Settings shows the effective backup
  folder; lock-screen hint for a second person. README "What profiles protect" lists what is
  not encrypted (titles and the rest were encrypted in 1.9.0).

### Released in v1.8.0

**Exports with their own password** (#80) -- an export opens in any Kavach vault. Before, it was
encrypted under the vault's own master key (password + per-vault salt), so it opened only in
the vault that made it, until the next master-password change. Design:
`docs/notes/portable-export-plan.md`; docs/ENCRYPTION.md "Export files".

- **Format version 2** -- PBKDF2 key from the export password, salt and iterations in the file.
  Version 1 files still import into the vault that made them. `VaultExportService`.
- **`POST /api/credentials/export` needs a TOTP code** (replaced the GET): the exporter picks
  the password, so without a code an unlocked vault could be read in full.
- **Documents are not included** (owner decision); the dialog points to backups.
- Favourites and password age survive an import. Audit: `VAULT_EXPORTED`, `VAULT_IMPORTED`.

### Released in v1.9.0

**Item titles, usernames, URLs, notes and tags encrypted** (#83; owner request 2026-12-12; design
`docs/notes/item-encryption-plan.md`, docs/ENCRYPTION.md "Item text", docs/BACKUP.md). Also
`Cache-Control: no-store` on every response (#82).

- One JSON blob per item under its DEK; duplicate titles via HMAC with a per-vault title key
  (re-wrapped by changePassword). Changeset 014 moves old text to `credential_plain`; the first
  unlock converts it (one transaction, 503 + retry on failure), then VACUUM + checkpoint.
- Owner decisions: old backups rotate out, not deleted; one-way upgrade (1.8.0 fails safely
  on a converted vault); rows whose DEK is already broken stay plain; type, favourite, dates
  and count stay plain.
- Startup backup postponed while held rows exist and the vault was never unlocked since the
  upgrade; the next unlock runs it.
- Lock screen shows the server's message for failures other than a wrong password.

### Released in v1.9.1

- **True black dark mode** (#86) -- background, sidebar and status bar `#000000`, panels
  `#0A0A0A`, raised `#121212`, neutral grey borders; light mode unchanged (owner tried bright
  white and kept ivory). Landing page and dark README screenshots match.
- Docs: running the jar on Windows with Smart App Control (#85).

### Released in v1.9.2

- **Address `https://kavach.localhost:<port>`** (#90) -- browser, tray and second launch open it
  (`BrowserOpener`); browsers resolve `*.localhost` to loopback. The certificate gains SANs
  (kavach.localhost, localhost, 127.0.0.1, ::1); an old CN-only cert is renewed once at startup,
  keeping `tls.key`. Upgraders see the certificate warning once more, and browser-side settings
  (remembered username, colour mode, expiry reminders) start fresh on the new origin.
- **Reveal zeroes its secrets** (#89) -- `OtpService.reveal` zeroes the DEK and plaintext bytes and
  holds the `MasterKeyLock` read lock.

## Planned Features (in priority order)

### UI conventions (from the v1.4.0 redesign)
Details in docs/ARCHITECTURE.md sections 8-9.
- One token sheet, `src/index.css`; light + dark, ONE gold accent (navy secondary);
  red/amber/green only for strength/problems. New tokens also go in `components/ui/cn.ts`.
- Item dialogs are route-backed (`lib/itemRoutes.ts`): links into /add, /edit/:id... pass
  `state: itemLinkState(location)`; App renders the screens at the background location.
- Brand images come from `scripts/icons/generate.mjs` (sources: the SVG marks and
  `kavach-banner.png`); never hand-edit the outputs.
- The gold banner in the sidebar corner was tried and deferred by the owner (trial image
  and compose.py in docs/notes/brand-preview/).
- Dev: open http://localhost:5173 typed in full (Firefox autocompletes https and fails
  with SSL_ERROR_RX_RECORD_TOO_LONG); port 8080 serves the last Maven-packaged frontend.
- Handoffs that add an npm dependency must say to install with Maven's bundled npm, or
  `npm ci` rejects the lockfile (in kavach-frontend, Bash:
  `PATH="$PWD/node:$PATH" node node/node_modules/npm/bin/npm-cli.js install`).

### 1. Code signing for Kavach.exe -- required before sharing the download
Windows Smart App Control blocks the unsigned jpackage launcher (CodeIntegrity events
3077/3033). Seen 2026-12-17 on the owner's machine: locally built `dist\Kavach\Kavach.exe` is
blocked too, not only browser-downloaded copies, so unblocking the zip does not help. The owner
runs the jar. A shortcut pointing straight at `java.exe`/`javaw.exe` from a JDK unpacked from a
zip (`C:\Software\OpenJDK-25.0.5`, every file Zone 3) is refused by the shell ("Dangerous file
extension from the web", no CodeIntegrity event); typing the command, or a shortcut via
`cmd.exe /c start "" ...javaw.exe -jar ...`, works (README "Download a release"). The bundled Java DLLs are already Eclipse-signed; only `Kavach.exe` needs it,
as a step in `release.yml` after jpackage. Options: Azure Artifact Signing (~$9.99/month,
individuals in US/Canada, publisher = own name) or SignPath Foundation (free for OSS,
publisher "SignPath Foundation", approval not guaranteed). Deferred (owner, 2026-12-15): Kavach
is for the owner's household only and the jar works. Revisit before sharing it more widely;
whether the owner is in the US/Canada is still open.

### 2. OWASP Dependency-Check in CI -- deferred (owner, 2026-12-17)
Deferred: Kavach listens only on 127.0.0.1, Dependabot does bump the Spring Boot parent (which
brings fixed Tomcat/Jackson/Logback), and the full plugin needs an NVD key plus regular
false-positive triage. Lighter option if revisited: a weekly OSV-Scanner workflow that opens an
issue. Original note:
Dependabot cannot see versions managed by the Spring Boot BOM (Spring, Tomcat, Jackson,
Logback) -- they carried ~40 open advisories with zero alerts until 2026-11-23. Add
`dependency-check-maven` as a CI job (NVD API key as a secret, fail on CVSS >= 7, tracked
suppression file). Until then, check with OSV against `mvn dependency:tree`.

### 3. Dead email-OTP code (partly)
Checked 2026-12-17. NOT all of `otp/` is dead: `OtpController` serves
`POST /api/credentials/{id}/reveal` and `OtpService.reveal` calls `TotpService`; `OtpModal.tsx`
and `useOtpFlow.ts` are live and take an authenticator code (historical names only). Dead:
`OtpFactory`, `OtpStore`, `OtpEntry`, the `notification/` package (email strategy only built
when `spring.mail.host` is set, which nothing sets), the unreferenced `OtpRateLimitException`
handler, `spring-boot-starter-mail`, and `app_config`. Check tests before removing; consider
renaming the live classes to `Reveal*` in the same PR.

### 4. Browser Extension
Autofill in browser login forms. Treated as v2.0 scope: roughly 2-3 weeks standalone, and
closer to a separate project than a feature.

Shape: a content script detects login forms and shows a credential picker, filling only on
an explicit click -- never auto-filling without confirmation. A background service worker
fetches credentials filtered by domain match.

Four problems to solve before any of that matters:
1. **Auth.** The JWT is `httpOnly` + `SameSite=Strict`, so an extension background worker
   cannot send it. Needs a dedicated long-lived extension API token and a backend endpoint
   to register and issue one.
2. **Self-signed cert.** `fetch()` from an extension to the local HTTPS port is rejected
   unless the user has trusted the cert. May require a separate HTTP-only local endpoint
   for extension use.
3. **Form detection.** SPAs, dynamically rendered forms and iframes make reliable
   detection genuinely hard.
4. **Publishing.** Chrome Web Store ($5 one-off), Firefox Add-ons (free); both review.

### 5. macOS Build
jpackage produces a `.dmg` by default. No Mac needed: GitHub-hosted macOS runners are free
for this public repo, so add a `macos-latest` job to `release.yml` and attach
`Kavach-vX.Y.Z-macos.dmg`. Code signing via Apple Developer ID certificate is required to
avoid Gatekeeper blocking.

### 6. Linux Build
jpackage produces a `.deb` (requires `dpkg-dev`) or `.rpm` (requires `rpm-build`). As with
macOS, add an `ubuntu-latest` job to `release.yml` and attach the package.

### 7. Playwright UI tests
Owner interest (2026-12-04), not yet scheduled. The README screenshot harness in
`kavach-frontend/e2e/` already starts the jar on a throwaway vault, seeds demo data and
produces TOTP codes (`e2e/support/`). UI tests would be a second Playwright project beside
`screenshots`.


### 8. Penetration test
Owner request 2026-12-17, not yet scheduled. Plan, set-up and checklist in docs/PENTEST.md:
ZAP (automated) + Burp Suite Community (manual) + testssl.sh + Nmap, against a throwaway vault
(`-Dkavach.data.dir`, ratelimit capacities raised), never a real profile. Open questions it
raises: `CorsConfig` allows `http://localhost:5173` with credentials in the packaged app, and
Swagger UI / `/api-docs` are public there. Findings go in its Results table, fixes via PRs.


## Dropped

- **Automatic update check on load** -- replaced 2026-11-24 (#43) by a manual "Check for
  updates" button in Settings. The banner never worked in the packaged app (CSP blocked
  it), and enabling it would have contacted GitHub on every unlock; local-first wins.
- **Other fixes for the Radix dialog scroll-lock CSP error** -- rejected 2026-11-24 in
  favour of the per-request style nonce (#49): `style-src 'unsafe-inline'` (allows any
  injected style); static CSS for `body[data-scroll-locked]` plus
  `scrollbar-gutter: stable` (restores the lock but the library still tries to inject, so
  the console error stays); replacing Radix Dialog with native `<dialog>` (large rewrite,
  harder to test in jsdom).

- **Per-credential TOTP storage** -- dropped 2026-05-30. Storing a credential's password
  and its TOTP secret in the same vault defeats the point of the second factor.
- **Five accent themes** (amber/sky/emerald/rose/violet) -- dropped 2026-11-24 with the UI
  redesign in favour of light/dark plus one gold accent taken from the logo. Fewer themes
  are what make the design look finished.
- **Liquibase 4 pin or a switch to Flyway** -- rejected 2026-11-23. Liquibase 5 is
  FSL-1.1-ALv2 (source-available; each release becomes Apache 2.0 after two years). Kavach
  is free and not a competing product, so FSL only requires the notice in
  `THIRD-PARTY-NOTICES.md`; 4.x gets no fixes and Flyway would mean rewriting migrations.
