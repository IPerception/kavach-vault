# Kavach

**Kavach** (कवच, Sanskrit for *shield*) is a local-first personal password manager.
All data stays on your machine: no cloud and no account. Kavach contacts GitHub only when you
click "Check for updates", and HaveIBeenPwned only when you run a breach check.

![Kavach vault dashboard, dark mode](docs/assets/screenshots/dashboard-dark.png)

- **Passwords and secure notes** with tags, favourites, search and a password generator.
- **Encrypted documents**: keep PDFs and images (PNG, JPEG, GIF, WebP) in the vault and view
  them inside Kavach.
- **A second factor for every secret**: revealing a password or opening a document needs a code
  from your authenticator app.
- **Password health**: weak and old passwords, plus a k-anonymity breach check.
- **Backups** to a folder you choose, on every startup or on demand.
- Light and dark mode, auto-lock after 10 minutes, CSV import from Chrome, LastPass and Bitwarden.

More in [Screenshots](#screenshots).

---

## Running the app

**Download a release**

[Releases](https://github.com/IPerception/kavach-vault/releases/latest) have
`Kavach-vX.Y.Z-windows-x64.zip` (bundles its own Java; unzip and run `Kavach.exe`) and
`kavach-vX.Y.Z.jar` (needs Java 25: `java -jar kavach-vX.Y.Z.jar`). `Kavach.exe` is not yet
code-signed, so Windows Smart App Control may block it when the zip comes from a browser
download; the jar is not affected.

**Option 1 — Native installer (build it yourself)**

Build the self-contained app-image (bundles its own JRE; no Java required on the machine).
Bundled runtime: Eclipse Temurin 25 (OpenJDK, free for personal and commercial use). The exact patch version is listed in each release's notes.

```bash
mvn clean install -P native-installer
```

Output: `dist/Kavach/Kavach.exe` (Windows). Launch it directly.
Kavach opens your browser, adds a shield to the system tray (Open Kavach / Lock vault / Exit),
and running `Kavach.exe` again just reopens the browser.
It has no window of its own; its log is in `~/.kavach/logs/kavach.log`.

**Option 2 — JAR**

Requires Java 25 or later (older versions fail with `UnsupportedClassVersionError`).
The released Windows zip bundles its own runtime and needs no Java.

```bash
mvn clean package
java -jar kavach-backend/target/kavach.jar
```

Kavach opens your browser at its address (`https://localhost:8080`, or 8090/8100 if 8080 is
taken); where there is no desktop it stays quiet, so open the printed address by hand. Running
it again for the same data folder reopens the browser instead of starting a second copy. The
current address is in `~/.kavach/kavach.port`.

> **First launch only:** the browser will show a "Your connection is not private" warning because
> Kavach uses a self-signed certificate for localhost HTTPS. Click **Advanced** then
> **Proceed to localhost** to continue. You will not see this warning again in the same browser
> session, and the cert is reused on every subsequent startup.

**Option 3 — Dev mode**

```bash
# Terminal 1: backend
mvn spring-boot:run -pl kavach-backend

# Terminal 2: frontend (with hot reload, proxies /api to localhost:8080)
cd kavach-frontend && npm run dev
```

---

## Screenshots

All screenshots use a demo vault with made-up data.

| | |
|---|---|
| ![Lock screen](docs/assets/screenshots/lock-screen.png) | ![Vault dashboard, light mode](docs/assets/screenshots/dashboard-light.png) |
| Lock screen | Vault, light mode |
| ![Revealing a password needs an authenticator code](docs/assets/screenshots/password-reveal.png) | ![Password health](docs/assets/screenshots/health.png) |
| Revealing a password (after an authenticator code) | Password health |
| ![Encrypted documents](docs/assets/screenshots/documents.png) | ![PDF viewer](docs/assets/screenshots/document-viewer.png) |
| Encrypted documents | Viewing a PDF inside Kavach |

They are generated, not hand-made: `cd kavach-frontend && npm run screenshots` starts the built
jar on a throwaway vault, fills it with demo data and captures each screen with Playwright.

---

## Data storage

The database and config live in `~/.kavach/` (created on first launch):

| Platform | Path                              |
|----------|-----------------------------------|
| Windows  | `%USERPROFILE%\.kavach\kavach.db` |
| macOS    | `~/.kavach/kavach.db`             |
| Linux    | `~/.kavach/kavach.db`             |

Encrypted documents are stored beside the database in `~/.kavach/documents/` as `.kvdoc` files.

### Backups

Choose a folder in **Settings > Backup destination**. Kavach then backs up on every startup
and whenever you click **Back up now**: a consistent copy of the database (newest 5 kept) and
the encrypted document files. Everything in the folder stays encrypted. To restore, see
[docs/BACKUP.md](docs/BACKUP.md).

For a manual snapshot of all of `~/.kavach` (database, WAL files, encrypted documents, TLS
keystore), close Kavach and run `scripts/backup-kavach.ps1` in PowerShell. It writes a verified,
timestamped zip to `~\KavachBackups` by default and keeps the newest 10 (`-Destination` and `-Keep` override
this). It refuses to run while Kavach is open. The zip contains TLS key material, so keep
the destination private.

```powershell
.\scripts\backup-kavach.ps1 -Destination D:\Backups\Kavach -Keep 20
```

---

## First launch

On first launch, Kavach runs a one-time setup wizard:

1. Create your master username and password.
2. Scan the QR code with an authenticator app (Google Authenticator, Authy, or any TOTP app).
3. Confirm with the 6-digit code to open your vault.

The master password is never stored. It derives an AES-256 key that encrypts everything at rest.
If forgotten, vault data is unrecoverable.

---

## Build reference

| Task                        | Command                                 |
|-----------------------------|-----------------------------------------|
| Full build (jar + frontend) | `mvn clean package`                     |
| Native app-image            | `mvn clean install -P native-installer` |
| Backend tests               | `mvn test -pl kavach-backend`           |
| Frontend tests              | `cd kavach-frontend && npm test`        |
| README screenshots          | `cd kavach-frontend && npm run screenshots` (after `mvn clean package`) |
| Swagger UI (dev only)       | `https://localhost:8080/swagger-ui.html` |

---

## Security notes

- Passwords are encrypted with AES-256-GCM using a per-credential key (DEK).
- The master key lives in memory only and is zeroed on logout, lock, or shutdown.
- Revealing a saved password, or opening or downloading a document, requires a TOTP code from
  your authenticator app. Each code works once.
- Documents are encrypted with their own key, like passwords. The viewer renders them in
  memory; a decrypted copy reaches disk only when you choose **Download**.
- The vault auto-locks after 10 minutes of inactivity.

See `docs/ARCHITECTURE.md`, `docs/ENCRYPTION.md` and `docs/BACKUP.md` for full technical details.

## Licence

Kavach is released under the MIT licence (see `LICENSE`). Bundled third-party components that are under other licences, including Liquibase, are listed in `THIRD-PARTY-NOTICES.md`.
