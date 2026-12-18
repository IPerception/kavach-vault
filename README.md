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
`kavach-vX.Y.Z.jar` (needs Java 25: `java -jar kavach-vX.Y.Z.jar`).

**Windows with Smart App Control on:** `Kavach.exe` is not code-signed yet, so Smart App
Control blocks it, including copies you build yourself. Use the jar instead:

- Typing `java -jar kavach-vX.Y.Z.jar` in a terminal works.
- A desktop shortcut that points straight at `java.exe` or `javaw.exe` is blocked ("Dangerous
  file extension from the web") when that Java was unpacked from a downloaded zip, because its
  files keep Windows' internet mark. Start it through `cmd.exe` instead, with **Run** set to
  **Minimized**:

  ```
  C:\Windows\System32\cmd.exe /c start "" "<java>\bin\javaw.exe" --enable-native-access=ALL-UNNAMED -jar "<folder>\kavach-vX.Y.Z.jar"
  ```

  A command window flashes briefly; Kavach keeps running with its tray icon. Add
  `--profile=<name>` at the end to skip the profile picker.

**Option 1 — Native installer (build it yourself)**

Build the self-contained app-image (bundles its own JRE; no Java required on the machine).
Bundled runtime: Eclipse Temurin 25 (OpenJDK, free for personal and commercial use). The exact patch version is listed in each release's notes.

```bash
mvn clean install -P native-installer
```

Output: `dist/Kavach/Kavach.exe` (Windows). Launch it directly.
Kavach opens your browser, adds a shield to the system tray (Open Kavach / Lock vault / Switch profile... / Exit),
and running `Kavach.exe` again shows the profile picker; choosing a profile that is already
open just opens it in a new browser tab.
It has no window of its own; its log is in the profile's folder (`logs/kavach.log`, see
[Profiles](#profiles)).

**Option 2 — JAR**

Requires Java 25 or later (older versions fail with `UnsupportedClassVersionError`).
The released Windows zip bundles its own runtime and needs no Java.

```bash
mvn clean package
java -jar kavach-backend/target/kavach.jar
```

Kavach asks which profile to open (see [Profiles](#profiles)), then opens your browser at its
address (`https://kavach.localhost:8080` for the first profile; other profiles use 8090, 8100 ... up
to 8190). Where there is no desktop it stays quiet and does not show the picker, so pass
`--profile=<name>` or `--new-profile=<name>` and open the printed address by hand. Running it
again for the same profile reopens the browser instead of starting a second copy. The
current address is in `kavach.port` in the profile's folder.

> **First launch only:** the browser will show a "Your connection is not private" warning because
> Kavach uses a self-signed certificate for HTTPS on your own computer. Click **Advanced** then
> **Proceed to kavach.localhost** to continue. You will not see this warning again in the same
> browser session, and the cert is reused on every subsequent startup. If you are upgrading, you
> will see the warning once more, because the certificate is renewed to include the new name.
> `https://localhost:<port>` still works too.

**Option 3 — Dev mode**

```bash
# Terminal 1: backend
mvn spring-boot:run -pl kavach-backend

# Terminal 2: frontend (with hot reload, proxies /api to localhost:8080)
cd kavach-frontend && npm run dev
```

Dev mode also shows the profile picker (or pass `--profile=<name>` as a program argument). The
frontend dev server proxies to port 8080, so run the profile that owns 8080 (the first one
you created) when using it.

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

Each profile's database and config live in its own folder, `~/.kavach/profiles/<name>/`
(created when you make the profile):

| Platform | Path                                            |
|----------|-------------------------------------------------|
| Windows  | `%USERPROFILE%\.kavach\profiles\<name>\kavach.db` |
| macOS    | `~/.kavach/profiles/<name>/kavach.db`           |
| Linux    | `~/.kavach/profiles/<name>/kavach.db`           |

Encrypted documents are stored beside the database in `documents/` as `.kvdoc` files. The
`~/.kavach` folder itself holds only the shared TLS certificate.

### Profiles

A profile is a separate vault: its own master password, authenticator, documents and backups.
Use one per person when several people share a computer. (Tags organise one person's items;
they do not separate vaults.)

- **Picker.** Every launch of `Kavach.exe` (or the jar) shows a list of profiles: choose one
  and click Open, or click New profile... and type a name (1 to 32 letters, digits, `-` or
  `_`, starting with a letter or digit; not case sensitive; not a Windows reserved name such
  as `CON` or `NUL`). A new profile starts at the setup wizard. Cancel quits.
- **Shortcuts.** Skip the picker with `Kavach.exe --profile=Anita` (the profile must exist).
  Make one desktop shortcut per person, with that in the shortcut's Target. `--new-profile=Anita`
  creates it and starts it.
- **Several at once.** Each open profile is its own Kavach process with its own tray icon and
  its own browser address (8080, 8090, ...). The tray menu has **Switch profile...** to open
  another. The tab title and status bar show which profile you are in.
- **Deleting a profile.** There is no delete button yet. Exit that profile, then delete its
  folder `~/.kavach/profiles/<name>/` by hand. This removes its database and documents for
  good; backups in your backup folder are separate.
- **Upgrading from a version without profiles.** The old vault files directly in `~/.kavach`
  are not migrated. Kavach ignores them and does not delete them; you start with no profiles
  and create one, which runs the setup wizard.

#### What profiles protect, and what they do not

Profiles keep vaults apart inside Kavach. They do not protect the files from someone using the
same Windows (or macOS/Linux) login: that person can open `~/.kavach/profiles/` and copy,
replace or delete any profile's folder.

- **Still protected in a copied folder:** passwords, secure notes, item titles, usernames,
  website addresses, tags, the notes field, documents and the authenticator secret. They are
  encrypted, and opening them needs that profile's master password. A copy can be attacked by
  guessing offline, with no lockout, so use a strong one.
- **Readable in a copied folder:** how many items there are, which are notes, which are
  favourites, and when each was created or changed. Not which accounts they are.
- **Before 1.9.0** titles, usernames, website addresses, tags and notes were stored as plain
  text. The first unlock after upgrading encrypts them and rewrites the database file. Backups
  and copies made earlier still contain them (see [docs/BACKUP.md](docs/BACKUP.md)).
- **Deletion:** only a backup helps. Keep it somewhere the other person cannot change.

For real separation, give each person their own login on the computer. Each login then has its
own `~/.kavach` folder.

### Moving items to another vault

**Settings > Export vault** saves your passwords and notes in one encrypted file. You choose an
export password for it and confirm with an authenticator code. To load it, open the other vault
(another profile or computer), choose **Settings > Import vault** and enter the export password.
Your master password is not needed for the file, and changing it later does not affect the file.

- Documents are not included; backups cover those.
- Items whose title already exists in the vault are skipped, not overwritten.
- If you forget the export password, the file cannot be opened.
- Files exported by 1.7.0 or earlier have no export password. They open only in the vault that
  made them, until its master password changes.

### Backups

Choose a folder in **Settings > Backup destination**. Kavach then backs up on every startup
and whenever you click **Back up now**, into a subfolder named after the profile: a consistent
copy of the database (newest 5 kept) and the encrypted document files. What is encrypted in the vault
stays encrypted in the backup (see the list above for what is not). To restore, see
[docs/BACKUP.md](docs/BACKUP.md).

For a manual snapshot of one profile (database, WAL files, encrypted documents), close that
profile and run `scripts/backup-kavach.ps1 -Profile <name>` in PowerShell. It writes a verified,
timestamped zip to `~\KavachBackups` by default and keeps the newest 10 (`-Destination` and `-Keep` override
this). It refuses to run while that profile is open, and does not copy other profiles or the
shared TLS certificate.

```powershell
.\scripts\backup-kavach.ps1 -Profile Anita -Destination D:\Backups\Kavach -Keep 20
```

---

## First launch

On first launch, create a profile in the picker; Kavach then runs a one-time setup wizard for it:

1. Create your master username and password.
2. Scan the QR code with an authenticator app (Google Authenticator, Authy, or any TOTP app).
3. Confirm with the 6-digit code to open your vault.

The master password is never stored. It derives an AES-256 key that protects your
passwords, secure notes, documents and authenticator secret.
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
- Revealing a saved password, opening or downloading a document, or exporting the vault requires
  a TOTP code from your authenticator app. Each code works once.
- Documents are encrypted with their own key, like passwords. The viewer renders them in
  memory; a decrypted copy reaches disk only when you choose **Download**.
- The vault auto-locks after 10 minutes of inactivity.

See `docs/ARCHITECTURE.md`, `docs/ENCRYPTION.md` and `docs/BACKUP.md` for full technical details.

## Licence

Kavach is released under the MIT licence (see `LICENSE`). Bundled third-party components that are under other licences, including Liquibase, are listed in `THIRD-PARTY-NOTICES.md`.
