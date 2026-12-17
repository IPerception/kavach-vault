# Kavach — Architecture Diagrams

> **Kavach** (कवच) — Sanskrit for *shield* or *armour*.

---

## 1. System Component Overview

```mermaid
graph TB
    subgraph Browser["Browser (localhost:port)"]
        direction TB
        React["React 19 + TypeScript"]
        Zustand["Zustand\nAuth / Lock State"]
        RQ["TanStack Query\nServer State & Caching"]
        RHF["React Hook Form + Zod\nInput Validation"]
    end

    subgraph SpringBoot["Spring Boot Backend (localhost:port)"]
        direction TB
        SC["Spring Security Filter Chain"]

        subgraph Controllers["API Layer"]
            AC["AuthController"]
            CC["CredentialController"]
            ALC["AuditLogController"]
        end

        subgraph Services["Service Layer"]
            AS["AuthService"]
            CS["CredentialService"]
            OS["OtpService"]
            NS["NotificationStrategy\n(Email / TOTP)"]
        end

        subgraph Crypto["Encryption Engine"]
            SKS["SessionKeyStore\nMaster Key in memory"]
            ES["EncryptionService\nAES-256-GCM Facade"]
            KDS["KeyDerivationService\nPBKDF2WithHmacSHA256"]
        end

        AuditPub["ApplicationEventPublisher\nAudit Observer"]
        MapStruct["MapStruct Mappers\nEntity ↔ DTO"]
    end

    subgraph Storage["Local Storage (on disk)"]
        SQLite["SQLite — kavach.db\nvault_user · credential\naudit_log · app_config"]
        Backups["Backups at the chosen destination\nkavach-backup-{timestamp}.db\n(VACUUM INTO, newest 5 kept)"]
    end

    SMTP["SMTP Server\n(External)"]

    React <-->|httpOnly JWT cookie| SC
    SC --> Controllers
    Controllers --> Services
    Controllers --> MapStruct
    Services --> Crypto
    Services --> AuditPub
    Services --> SQLite
    OS --> NS
    NS -->|OTP email| SMTP
    AuditPub -->|audit_log INSERT| SQLite
    SQLite -.->|startup backup| Backups
```

---

## 2. Authentication & Session Flow

```mermaid
sequenceDiagram
    actor User
    participant FE as React Frontend
    participant SEC as Spring Security
    participant Auth as AuthService
    participant KDS as KeyDerivationService
    participant SKS as SessionKeyStore
    participant DB as SQLite

    alt First Launch (no vault_user row)
        FE->>User: Show Setup Wizard
        User->>FE: Master password + email + SMTP
        FE->>Auth: POST /api/auth/setup
        Auth->>KDS: PBKDF2(password, newSalt, 600k iterations)
        KDS-->>Auth: Master Key
        Auth->>DB: INSERT vault_user (hash, salt, email)
        Auth->>DB: INSERT app_config (SMTP, encrypted with Master Key)
        Auth-->>FE: 201 Created
    end

    User->>FE: Enter master password
    FE->>SEC: POST /api/auth/login {password}
    SEC->>Auth: forward
    Auth->>DB: SELECT vault_user (hash, salt)
    Auth->>KDS: PBKDF2(password, salt, 600k iterations)
    KDS-->>Auth: Master Key (byte[])
    Auth->>Auth: Verify hash — constant-time compare

    alt Invalid password
        Auth->>Auth: Increment fail counter (Bucket4j)
        Auth-->>FE: 401 Unauthorized
        Note over Auth: After 5 failures → 15-min lockout
    end

    Auth->>SKS: storeKey(masterKey)
    Auth->>Auth: Issue JWT (HS256, 10 min, httpOnly + SameSite=Strict cookie)
    Auth-->>FE: 200 OK + Set-Cookie: jwt
    FE->>FE: Zustand: status = unlocked
    Note over FE: InactivityWatcher starts 10-min countdown

    alt User idle 10 min
        FE->>SEC: POST /api/auth/logout
        SEC->>Auth: forward
        Auth->>SKS: clear() — zeros byte[], nulls reference
        Auth-->>FE: 200 OK + Clear-Cookie
        FE->>FE: Zustand: status = locked
    end
```

---

## 3. Credential Reveal Flow (OTP)

```mermaid
sequenceDiagram
    actor User
    participant FE as React Frontend
    participant API as CredentialController
    participant OS as OtpService
    participant ES as EncryptionService
    participant SKS as SessionKeyStore
    participant Pub as EventPublisher
    participant Mail as SMTP
    participant DB as SQLite

    User->>FE: Click "Reveal Password"
    FE->>API: POST /api/credentials/{id}/request-otp
    API->>OS: requestOtp(credentialId, userId)

    alt Too many OTP requests (>3 per 15 min)
        OS-->>API: TooManyRequestsException
        API-->>FE: 429 Too Many Requests
    end

    OS->>OS: OtpFactory — SecureRandom 6-digit code
    OS->>OS: Store OtpEntry {code, expiry=+5min, attempts=0}
    OS->>Mail: Send OTP email
    API-->>FE: 200 OK

    FE->>FE: Show OtpModal (5-min countdown timer)
    User->>FE: Enter OTP code
    FE->>API: POST /api/credentials/{id}/reveal {otp}
    API->>OS: validateOtp(credentialId, otp)
    OS->>OS: MessageDigest.isEqual() — constant-time compare

    alt Invalid or expired OTP
        OS-->>API: InvalidOtpException
        API-->>FE: 400 Bad Request (ProblemDetail)
    end

    OS->>OS: Delete OtpEntry — single use
    API->>DB: SELECT credential (encrypted_password, dek_encrypted, iv, salt)
    API->>SKS: getKey() → Master Key
    API->>ES: decrypt(dek_encrypted, masterKey, iv)
    ES-->>API: DEK (byte[])
    API->>ES: decrypt(encrypted_password, DEK, iv)
    ES-->>API: Plaintext password (char[])
    API->>Pub: publish(CredentialAccessedEvent — VIEW)
    Pub->>DB: INSERT audit_log (async listener)
    API-->>FE: 200 OK {password}

    FE->>FE: Display password (60s auto-vanish countdown)
    Note over FE: ClipboardCopy auto-clears after 30s
    FE->>FE: Auto-clear password from DOM after 60s
```

---

## 4. Encryption Key Hierarchy

```mermaid
flowchart TD
    MP(["Master Password\nchar[]"])
    SALT(["PBKDF2 Salt\nrandom · stored in vault_user"])
    KDS["KeyDerivationService\nPBKDF2WithHmacSHA256\n600,000 iterations"]
    MK(["Master Key\nbyte[] — SessionKeyStore only\nzeroed on logout / lock"])

    DEK_ENC(["Encrypted DEK\nstored in credential.dek_encrypted"])
    IV1(["IV₁\nstored in credential"])
    ES1["EncryptionService\nAES-256-GCM\ndecrypt DEK"]
    DEK(["Per-Credential DEK\nbyte[] — ephemeral\nzeroed after use"])

    PW_ENC(["Encrypted Password\nstored in credential.encrypted_password"])
    IV2(["IV₂\nstored in credential"])
    ES2["EncryptionService\nAES-256-GCM\ndecrypt password"]
    PW(["Plaintext Password\nchar[] — ephemeral\nauto-vanish 60s"])

    MP --> KDS
    SALT --> KDS
    KDS --> MK

    MK --> ES1
    DEK_ENC --> ES1
    IV1 --> ES1
    ES1 --> DEK

    DEK --> ES2
    PW_ENC --> ES2
    IV2 --> ES2
    ES2 --> PW
```

---

## 5. Spring Security Filter Chain

```mermaid
flowchart LR
    REQ(["Incoming\nRequest"])

    F1["SecurityHeadersFilter\nX-Frame-Options: DENY\nX-Content-Type-Options: nosniff\nCSP: default-src 'self'"]
    F2["RateLimitFilter\nBucket4j\nlogin + OTP endpoints"]
    F3["JwtAuthFilter\nvalidate httpOnly cookie\nreject expired tokens"]

    CHECK{Route?}

    PUBLIC["/api/auth/**\n(public)"]
    PROTECTED["/api/**\n(protected)"]

    VALID{Valid JWT?}

    CTRL["Controller"]
    ERR(["401 Unauthorized\nProblemDetail"])

    REQ --> F1 --> F2 --> F3 --> CHECK
    CHECK -- public --> PUBLIC --> CTRL
    CHECK -- protected --> PROTECTED --> VALID
    VALID -- yes --> CTRL
    VALID -- no/expired --> ERR
```

---

## 6. Design Patterns — Interaction Map

```mermaid
flowchart TD
    subgraph Frontend["Frontend Patterns"]
        CP["Container / Presentational\nCredentialListContainer → CredentialListView"]
        CH["Custom Hooks\nuseInactivityWatcher\nuseOtpFlow · useClipboard"]
        CC2["Compound Components\nOtpModal.Trigger\nOtpModal.Content · OtpModal.Timer"]
        OBS_FE["Observer\nInactivityWatcher → Zustand store"]
    end

    subgraph Backend["Backend Patterns"]
        FAC["Facade\nEncryptionService\nhides KDS + AES-GCM primitives"]
        SL["Service Layer\nbusiness logic only in @Service\ncontrollers delegate immediately"]
        REP["Repository\nall DB access via\nSpring Data JPA repos"]
        FACT["Factory\nOtpFactory\ncreates OtpEntry objects"]
        STRAT["Strategy\nNotificationStrategy\nEmail → TOTP (Phase 10)"]
        OBS_BE["Observer (Spring Events)\nCredentialAccessedEvent\n→ AuditLogListener → DB"]
        COC["Chain of Responsibility\nSecurity Filter Chain\nSecurityHeaders → RateLimit → JWT"]
        BUILD["Builder\nLombok @Builder\nall DTOs + request/response"]
        NULL["Null Object\nAnonymousKavachSession\nsafe no-ops when unlocked"]
    end

    CP --> CH
    CH --> OBS_FE
    CP -->|TanStack Query| SL
    SL --> FAC
    SL --> FACT
    SL --> STRAT
    SL --> OBS_BE
    SL --> REP
    FAC --> REP
    COC --> SL
```

---

## 7. Data Flow — Add Credential

```mermaid
flowchart TD
    User(["User\nenters credential"])
    ZOD["Zod Schema\nfrontend validation"]
    API["POST /api/credentials\nBean Validation @Valid"]
    CS["CredentialService"]
    SKS["SessionKeyStore\ngetKey → Master Key"]
    ES["EncryptionService"]

    subgraph Encryption["Encryption Steps"]
        GEN_DEK["Generate random DEK\nSecureRandom"]
        ENC_PW["AES-256-GCM\nencrypt password\nwith DEK + IV₂"]
        ENC_DEK["AES-256-GCM\nencrypt DEK\nwith Master Key + IV₁"]
    end

    MAP["MapStruct\nDTO → Entity"]
    DB["SQLite\ncredential row"]
    PUB["EventPublisher\nCredentialCreatedEvent"]
    AUDIT["audit_log\nCREATE event"]

    User --> ZOD
    ZOD --> API
    API --> CS
    CS --> SKS
    SKS --> ES
    ES --> GEN_DEK
    GEN_DEK --> ENC_PW
    ENC_PW --> ENC_DEK
    ENC_DEK --> MAP
    MAP --> DB
    CS --> PUB
    PUB --> AUDIT
```

---

## 8. Frontend Design Tokens

The UI is styled from one token sheet, `kavach-frontend/src/index.css` (Tailwind 4,
CSS-first, no `tailwind.config.js`):

- Raw tokens are CSS variables named `--k-*`. `:root` holds the light values; `:root.dark`
  overrides them. `useKavachStore.setColorMode` toggles the `dark` class on `<html>`.
- `@theme inline` maps each token to a Tailwind colour (`bg-panel`, `text-soft`,
  `border-border`, `bg-accent/15`...). `inline` keeps the `var()` reference, so opacity
  modifiers work and dark mode flips the value without `dark:` variants in components.
- One accent: gold, taken from the logo (`accent`, `accent-line`, `accent-text`), with navy
  (`tile`, `tile-fg`) as the secondary. Red / amber / green (`weak-*`, `fair-*`, `ok-*`)
  mean password strength or a problem and nothing else.
- `src/components/ui/cn.ts` extends `tailwind-merge` with these token names; add a new
  token there too, or `cn()` may drop one of two conflicting classes.
- Brand assets are generated, not hand-edited: `scripts/icons/generate.mjs` builds the
  favicon, the `Kavach.exe` icon and the lock-screen banner from the sources in that
  folder.

## 9. Per-row Password Strength: where the score comes from

The vault list shows a strength chip per password, but the list endpoint
(`GET /api/credentials`) never decrypts a password. (Since 1.9.0 it does decrypt each item's
title and details under the item DEK, so it needs the master key; see ENCRYPTION.md "Item
text".) The chips come
from the Health endpoint (`GET /api/credentials/health`), which decrypts each password in
memory, scores it, zeroes the buffers and returns only `id`, score, label, duplicate flag
and dates. The dashboard joins the two by id (`useVaultAttention`). While health is
loading or fails, the chips are simply absent; the list never waits for it.

Rejected alternatives:

- **Strength on the list DTO.** The list would decrypt every password on every fetch, and
  five screens read that query.
- **Score stored at save time.** It would write "this account's password is weak" into
  `kavach.db` and every rolling backup, readable by anyone holding the file. Existing rows
  would need a backfill, which needs the master key, so it could not be a Liquibase
  changeset.

"Needs attention" combines weak (score <= 1) with stale passwords: password age is
`passwordChangedAt` (only set when the password itself changes), falling back to
`updatedAt`, compared with the user's expiry setting (default 90 days).

## 10. Encrypted Documents

PDFs and images (PDF, PNG, JPEG, GIF, WebP; 50 MB each, chosen by magic bytes, never by
file name) are stored encrypted beside the database, not inside it.

**Layout on disk** (one profile's data folder, `~/.kavach/profiles/<name>/`; section 11):

```
kavach.db                        document rows: encrypted title, mime type, size, file id, wrapped DEK
documents/<fileId>.kvdoc         AES-256-GCM ciphertext of the file (fileId = 32 lowercase hex)
documents/<fileId>.kvdoc.tmp     in-flight write, removed on startup
documents/orphaned/              quarantine for .kvdoc files no row references
```

The original file name is never stored or logged; the browser sends a generic part name and
a separate title field.

**Write ordering.** The database and the folder are two sources of truth, so order
matters and nothing holds a DB connection during file I/O:

1. Sniff the type, create a DEK, encrypt the file and the title in memory.
2. Write `<fileId>.kvdoc.tmp`, fsync, atomic rename to `.kvdoc`.
3. Insert the row (its own short transaction). If the insert fails, delete the `.kvdoc`.
4. Delete: remove the row first, then the file. A failed file delete is logged only.
5. Rename touches the database only (title and `updated_at`); the `.kvdoc` is unchanged.

A crash between steps 2 and 3 leaves an undecryptable orphan, which is harmless.

**Reconciliation (on startup).** `*.kvdoc.tmp` files older than the JVM start are deleted.
A `.kvdoc` that no row references (and that predates the JVM start) is moved to
`documents/orphaned/`, never deleted: a wrong, reset or older database must not be able to
wipe gigabytes that another database could still decrypt. Quarantine is cleared by hand.
A row whose file is missing is not an error at startup: the list endpoint computes
`fileMissing` live, and open/download answer 409 `DOCUMENT_FILE_MISSING` without asking
for a code. A row whose key or title cannot be decrypted is listed as `unreadable` with a
placeholder title so it cannot hide the rest of the list; it can only be deleted.

**Backup mirror.** A backup (startup when a destination is set, or "Back up now") does a
`VACUUM INTO` snapshot to `kavach-backup-<yyyyMMdd-HHmmss>.db.part`, copies every `.kvdoc`
that snapshot references into `<destination>/kavach-documents/` (only if absent or of a
different size), then renames the snapshot into place and keeps the newest 5. A live file
that is missing is counted (`documentsMissing`) and its older mirror copy is kept. A mirror
file is pruned only when none of the 5 kept databases and not the live database references
it, so deleting a document leaves its backup copy until the backups rotate; if any kept
database cannot be read, nothing is pruned. "Restore from backup" on one document copies the
mirror file back after verifying it decrypts under the row's DEK. Full restore:
[BACKUP.md](BACKUP.md).

**TOTP rules.** Every open and every download takes a code (`POST /api/documents/{id}/content`
and `/download`). Codes are single use everywhere (reveal, open, download): the server
accepts a code only if its 30 s time step is newer than the last one accepted for that
user, so viewing and then downloading needs the next code. A replay of an already-used
valid code answers 401 with `code: CODE_ALREADY_USED` and is not counted as a failure; wrong
codes are limited to 5 per 5 minutes per user (429, even for a correct code during the
lockout), plus a per-IP bucket on these endpoints. Both are in memory and reset on restart.

**Master-key lock.** `MasterKeyLock` (read/write): a master password change takes the write
lock while it re-wraps every credential DEK, document DEK and the TOTP secret; uploads,
renames and credential saves take the read lock, so nothing is ever wrapped under a key that
is replaced mid-operation. `.kvdoc` files are not touched by a password change.

**Browser.** The decrypted bytes live only in memory (Blob -> object URL / pdf.js document)
and are released when the viewer closes or the vault locks (the whole private tree
unmounts; wheel scrolling counts as activity for the inactivity lock). pdf.js is loaded on
demand; its worker, cmaps and standard fonts are same-origin files under `/pdfjs/` (copied
from `node_modules` by `scripts/copy-pdfjs-assets.mjs`), run with `useWasm: false` and
`disableFontFace: true`, and draw to a canvas only. The CSP gained only `img-src 'self' blob:`
and `object-src 'none'`; workers fall under `default-src 'self'`.

## 11. Profiles

A profile is a separate vault for a different person on the same computer: its own master
password, authenticator, keys, documents and backups. Profiles are not sections of one vault.
There is no "default" profile and nothing is shared between profiles except the localhost
TLS certificate.

**Layout on disk:**

```
~/.kavach/
  kavach.p12, tls.key, tls.lock    machine-wide: shared localhost certificate (tls.lock guards creating it)
  profiles/<name>/                 one complete vault per profile (the "data folder")
    profile.properties             port=<preferred port>
    kavach.db, documents/, logs/, backup-destination.txt   as in section 10
    kavach.port, kavach.lock       present while that profile runs
```

Files directly in `~/.kavach` from before profiles (`kavach.db`, `documents/`, ...) are not
migrated: Kavach ignores them and never deletes them. Upgrading starts with no profiles.

**Names.** `^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$`, unique ignoring case (shown as typed), and not a
Windows reserved name (CON, PRN, AUX, NUL, COM1-9, LPT1-9). A name reaches the file system
only through `Profiles.dataDirFor`, which validates it and checks the result stays inside
`profiles/`. There is no rename or delete: to delete a profile, close it and remove its
folder by hand.

**Launch rules** (`ProfileSelection.resolve`, called first in `KavachApplication.main`):

1. `kavach.data.dir` set explicitly (tests, the Playwright harness, dev): used as-is, no
   profile, no picker, certificate in that folder. Same behaviour as before profiles.
2. `--profile=<name>`: the folder must exist, else an error (never auto-created, so a typo
   cannot make a new empty vault).
3. `--new-profile=<name>`: creates the profile and starts it. Using both flags is an error.
4. Neither flag: the Swing picker (`ProfilePicker`: Open, New profile..., Cancel) on every
   launch, never "reopen the last one". Cancel exits 0.
5. Neither flag and not interactive (headless, or `kavach.open-browser=false`): error
   "No profile given", exit 1.

Errors go to `<root>/logs/kavach.log` (`StartupFailureLog`), stderr, and a dialog when
interactive. The two flags are stripped from the arguments before Spring sees them.
`main` then sets the system properties `kavach.data.dir`, `kavach.profile` and
`kavach.preferred-port` and continues as before: `InstanceLock` on the profile's folder,
`SecondLaunch`, certificate, Spring.

**One process per profile.** Each profile is its own JVM with its own `SessionKeyStore`,
master key, random JWT signing key, session id, rate limiters, TOTP replay state and
database. Running the same profile twice takes the second-launch path (opens the browser at
the running one). The tray menu gains "Switch profile..." (`ProfileLauncher`): it shows the
picker and starts another Kavach process with `--profile=<name>` or `--new-profile=<name>`
(the packaged `Kavach.exe` via `jpackage.app-path`, or `java -jar` for a jar run; the item is
hidden when neither applies). The tooltip reads "Kavach - <name>". Exiting one profile does
not stop the others. Each running profile has its own tray icon.

**Ports.** `PortSelector` tries `kavach.preferred-port` first (a profile's `port` in
`profile.properties`: the lowest free one of 8080, 8090, ... 8190 among existing profiles at
creation, none once all 12 are taken), then 8080 to 8190 in steps of 10, then an
OS-assigned port. `kavach.port` is written from the port the server actually bound, in the
profile's folder. With more than 12 running
profiles the OS-assigned port is used, and the browser asks about the certificate again for that run.
The browser sees each profile as a separate origin, so the remembered username (keyed by
`vaultId`), the colour mode and, from this release, the expiry-reminder settings (keyed by
`vaultId`) are stored per port.

**Session cookie.** The JWT cookie is `kavach-token-<lower-cased profile>` (`kavach-token`
without a profile). Cookies ignore ports, so one shared name would let profiles on
`localhost:8080` and `localhost:8090` overwrite and log each other out. `JwtAuthFilter` reads
and clears only its own cookie. The name is not the security boundary: a token for another
profile fails because each process signs with its own random key (unless `kavach.jwt.secret`
is set) and checks the per-unlock `sid` against its own `SessionKeyStore`. Known and not
new: `SameSite=Strict` does not separate localhost ports.

**Shared certificate.** `kavach.p12` and `tls.key` stay in `~/.kavach` so the browser trusts
one certificate for every port. `CertificateService.ensureCertificateLocked` creates it under
an OS file lock on `tls.lock`, so two first launches cannot write a mismatched pair.

**Backups.** Per-profile subfolder in the destination: see [BACKUP.md](BACKUP.md).

**Frontend.** `/api/auth/status` returns `profile` (null when started with an explicit data
dir). When it is non-null the lock screen shows a profile chip, the status bar shows the
name and `document.title` is "Kavach - <name>". Settings shows the effective backup folder
(`GET /api/backup` returns `folder`).
