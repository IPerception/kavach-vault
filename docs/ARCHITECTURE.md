# Kavach — Architecture Diagrams

> **Kavach** (कवच) — Sanskrit for *shield* or *armour*.

---

## 1. System Component Overview

```mermaid
graph TB
    subgraph Browser["Browser (https://localhost:port)"]
        direction TB
        React["React 19 + TypeScript"]
        Zustand["Zustand<br/>Lock state, color mode"]
        RQ["TanStack Query<br/>Server state and caching"]
        RHF["React Hook Form + Zod<br/>Input validation"]
    end

    subgraph Desktop["Start-up and desktop (before and beside Spring)"]
        direction TB
        PS["ProfileSelection + ProfilePicker<br/>--profile, --new-profile, Swing picker"]
        IL["InstanceLock + SecondLaunch<br/>one process per profile"]
        PORT["PortSelector<br/>writes kavach.port"]
        DI["DesktopIntegration + KavachTray<br/>browser, tray: Open, Lock, Switch profile, Exit"]
        SFL["StartupFailureLog<br/>logs/kavach.log"]
    end

    subgraph SpringBoot["Spring Boot Backend (https://localhost:port)"]
        direction TB
        SC["Spring Security filter chain<br/>(section 5)"]

        subgraph Controllers["API layer"]
            AC["AuthController<br/>/api/auth: register, login, logout,<br/>status, change-password, totp"]
            CC["CredentialController<br/>/api/credentials: CRUD, notes, health,<br/>breach-check, export, import, import-csv"]
            OC["OtpController<br/>POST /api/credentials/id/reveal"]
            DC["DocumentController<br/>/api/documents"]
            BC["BackupController<br/>/api/settings/backup"]
            ALC["AuditLogController"]
        end

        subgraph Services["Service layer"]
            AS["AuthService"]
            CS["CredentialService"]
            OS["OtpService<br/>(reveal)"]
            TS["TotpService<br/>codes, replay and failure limits"]
            DS["DocumentService"]
            VES["VaultExportService<br/>export v2 with its own password"]
            CSV["CsvImportService"]
            HIBP["HibpService<br/>k-anonymity breach check"]
            BS["BackupService<br/>VACUUM INTO + documents mirror"]
            ITC["ItemTextConversion<br/>one-time upgrade at unlock"]
        end

        subgraph Crypto["Encryption engine"]
            SKS["SessionKeyStore<br/>master key + session id in memory"]
            ES["EncryptionService<br/>AES-256-GCM facade"]
            KDS["KeyDerivationService<br/>PBKDF2WithHmacSHA256"]
            MKL["MasterKeyLock<br/>read / write lock"]
        end

        AuditPub["ApplicationEventPublisher<br/>AuditEvent"]
        AuditL["AuditLogListener"]
        MapStruct["MapStruct mappers<br/>Entity to DTO"]
    end

    subgraph Profile["Profile data folder: ~/.kavach/profiles/name/"]
        SQLite["SQLite kavach.db<br/>vault_user, credential, credential_plain,<br/>document, audit_log, app_config"]
        Docs["documents/*.kvdoc<br/>encrypted files (section 10)"]
        Files["profile.properties, logs/, kavach.port,<br/>kavach.lock, backup-destination.txt"]
    end

    TLS["~/.kavach (shared)<br/>kavach.p12, tls.key, tls.lock"]
    Backups["Backup destination, per profile folder<br/>kavach-backup-timestamp.db (newest 5)<br/>kavach-vault-id.txt, kavach-documents/"]
    PwnedAPI["api.pwnedpasswords.com<br/>(5-character hash prefix only)"]
    GitHub["api.github.com<br/>(release check)"]

    React <-->|httpOnly JWT cookie| SC
    React -.->|manual update check, on click| GitHub
    SC --> Controllers
    Controllers --> Services
    Controllers --> MapStruct
    Services --> Crypto
    Services --> AuditPub
    AuditPub --> AuditL
    AuditL -->|audit_log INSERT| SQLite
    Services --> SQLite
    DS --> Docs
    HIBP --> PwnedAPI
    BS -.->|startup and Back up now| Backups
    SQLite -.-> BS
    Docs -.-> BS
    PS --> IL --> PORT
    DI -->|Lock vault| AS
    Desktop -.->|sets kavach.data.dir, kavach.profile| SpringBoot
    TLS -.->|certificate| SpringBoot
```

Notes on the diagram:

- **Reveals use an authenticator app (TOTP), not email.** The reveal endpoint lives in the
  `otp` package (`OtpController`, `OtpService`) for historical reasons, but `OtpService.reveal`
  checks the code with `TotpService`. Nothing sends email: see section 6 for the unused
  email code that is still in the repository.
- **Outbound calls.** The server calls only `api.pwnedpasswords.com`, and only for the breach
  check (a SHA-1 prefix of 5 characters, with padding). The update check is made by the
  browser to `api.github.com`, only when "Check for updates" is clicked in Settings; that is
  why the CSP has a `connect-src` entry for it (section 5).
- **Profiles.** Each profile is its own process with its own data folder (section 11). Only
  the TLS certificate is shared.
- **`app_config`.** The table exists (`AppConfig` entity and repository), but no service reads
  or writes it in the current code.

---

## 2. Authentication & Session Flow

```mermaid
sequenceDiagram
    actor User
    participant FE as React Frontend
    participant SEC as Filter chain
    participant Auth as AuthService
    participant ITC as ItemTextConversion
    participant KDS as KeyDerivationService
    participant SKS as SessionKeyStore
    participant DB as SQLite

    alt First launch (no vault_user row)
        FE->>User: Setup wizard
        User->>FE: Username, email, master password
        FE->>Auth: POST /api/auth/register
        Auth->>DB: INSERT vault_user (bcrypt hash, new PBKDF2 salt)
        Auth-->>FE: 201 Created
        FE->>SEC: POST /api/auth/login (the wizard signs in right away)
        FE->>SEC: POST /api/auth/totp/setup
        SEC-->>FE: secret + QR code URI (email is the account label)
        User->>FE: Scans QR, enters first 6-digit code
        FE->>SEC: POST /api/auth/totp/confirm
        Note over SEC: TotpService stores the secret wrapped under the master key
    end

    User->>FE: Username + master password
    FE->>SEC: POST /api/auth/login
    SEC->>SEC: RateLimitFilter: 5 login POSTs per IP per 15 min
    SEC->>Auth: login(request, ip)
    Auth->>DB: SELECT vault_user by username
    Auth->>Auth: bcrypt matches(password, hash)

    alt Unknown user or wrong password
        Auth->>DB: audit LOGIN_FAILED (wrong password only)
        Auth-->>FE: 401 Unauthorized
    end

    Auth->>KDS: PBKDF2(password, salt, 600k iterations)
    KDS-->>Auth: Master key (byte[], zeroed after use)
    Auth->>ITC: convertPending(userId, masterKey)

    alt Conversion of pre-1.9.0 item text fails
        ITC-->>FE: 503 (VaultUpgradeException), nothing changed, no session
    end

    Auth->>SKS: startSession(masterKey) - new random session id (sid)
    Auth->>DB: audit LOGIN
    Auth-->>FE: 200 OK + Set-Cookie kavach-token-profile (JWT: HS256, 10 min, sid claim)
    FE->>FE: Zustand: status = unlocked

    Note over SEC: Every later request: JwtAuthFilter checks the sid against SessionKeyStore and re-issues the cookie (sliding 10 min)

    alt User idle 10 min (useInactivityWatcher)
        FE->>SEC: POST /api/auth/logout
        SEC->>Auth: logout
        Auth->>SKS: clear() - zero key, drop sid
        Auth-->>FE: 200 OK + clear cookie
        FE->>FE: Zustand: status = locked
    end
```

What the diagram does not show:

- **One active unlock.** `SessionKeyStore.startSession` replaces the session id, so a token
  from an earlier login (for example another browser) stops working at the next request.
  Lock, logout and a restart drop the id too, and the signing key is random per start unless
  `kavach.jwt.secret` is set. Changing the master password keeps the session id; the
  controller still clears the cookie in that response.
- **Lock paths.** The inactivity timer, the Lock button and the tray's "Lock vault" all end
  in `AuthService.logout`, which only clears the store (no audit event). The tray calls it
  directly; the browser's old cookie is then rejected by `JwtAuthFilter`, which clears it.
- **Lock-out.** The login limit is a per-IP bucket: 5 login requests per 15 minutes, counted
  whether or not they succeed (section 5). The separate per-user limit on authenticator codes
  is in section 3.
- **Unlock from a pre-1.9.0 vault** converts item text in one transaction before the session
  starts, then scrubs the database file (docs/ENCRYPTION.md, "Item text").

---

## 3. Credential Reveal Flow (authenticator code)

```mermaid
sequenceDiagram
    actor User
    participant FE as React Frontend (OtpModal)
    participant RL as RateLimitFilter
    participant API as OtpController
    participant OS as OtpService
    participant TS as TotpService
    participant ES as EncryptionService
    participant SKS as SessionKeyStore
    participant Pub as EventPublisher
    participant DB as SQLite

    User->>FE: Click "Reveal"
    FE->>User: Ask for the 6-digit code from the authenticator app
    User->>FE: Enter code
    FE->>RL: POST /api/credentials/{id}/reveal {otp}

    alt More than 10 code requests from the IP in 1 minute
        RL-->>FE: 429 Too Many Requests (ProblemDetail)
    end

    RL->>API: forward
    API->>OS: reveal(id, code, username)
    OS->>DB: SELECT credential (must belong to the user, else 404)
    OS->>TS: isValidCode(code, username)
    TS->>SKS: getKey() - master key
    TS->>ES: decrypt(totp_secret_encrypted, masterKey)

    alt 5 wrong codes in 5 minutes for this user
        TS-->>FE: 429 (even for a correct code until the window passes)
    end

    alt Code's 30 s time step is not newer than the last accepted one
        TS-->>FE: 401 code CODE_ALREADY_USED (not counted as a failure)
    end

    alt Wrong code
        TS-->>OS: false
        OS-->>FE: 401 Unauthorized (ProblemDetail)
    end

    TS-->>OS: true (time step recorded, failures reset)
    OS->>SKS: getKey()
    OS->>ES: decrypt(dek_encrypted, masterKey)
    ES-->>OS: DEK
    OS->>ES: decrypt(encrypted_password, DEK)
    ES-->>OS: password bytes
    OS->>Pub: AuditEvent VIEW
    Pub->>DB: INSERT audit_log
    OS-->>FE: 200 OK {password}

    FE->>FE: Show password (60 s countdown, then cleared)
    Note over FE: Copy to clipboard is cleared after 30 s (retried on the next click or key if the browser blocks it)
```

- Codes are single use and the limits are in memory, per user, and reset on restart
  (`TotpService`). They apply to every code in the app, not only reveals.
- **Other places that take a code:** exporting the vault (`POST /api/credentials/export`),
  and opening or downloading a document (`POST /api/documents/{id}/content` and `/download`).
  They use the same `TotpService` and the same per-IP bucket. Details for documents are in
  section 10; the export format is in docs/ENCRYPTION.md, "Export files".
- Notes are revealed the same way (`credential_type = NOTE`); only the labels differ.

---

## 4. Encryption Key Hierarchy

```mermaid
flowchart TD
    MP(["Master password<br/>char[]"])
    SALT(["PBKDF2 salt<br/>random, vault_user.pbkdf2_salt"])
    KDS["KeyDerivationService<br/>PBKDF2WithHmacSHA256<br/>600,000 iterations"]
    MK(["Master key<br/>byte[] in SessionKeyStore only<br/>zeroed on logout, lock and shutdown"])

    CDEK(["Credential DEK<br/>credential.dek_encrypted"])
    DDEK(["Document DEK<br/>document.dek_encrypted"])
    TOTP(["TOTP secret<br/>vault_user.totp_secret_encrypted"])
    TKEY(["Title key<br/>vault_user.title_key_encrypted"])

    PW(["Password or note body<br/>credential.encrypted_password"])
    DET(["Item text as one JSON blob<br/>credential.details_encrypted<br/>title, username, URL, notes, tags"])
    FILE(["Document file<br/>documents/fileId.kvdoc"])
    DTITLE(["Document title<br/>document row"])
    MAC(["title_mac<br/>HMAC-SHA256 of the title<br/>unique per user, blocks duplicate titles"])

    EP(["Export password"])
    EKDF["PBKDF2, own salt and iterations<br/>stored in the export file"]
    EFILE(["Export file (format version 2)"])

    MP --> KDS
    SALT --> KDS
    KDS --> MK

    MK -->|"AES-256-GCM wrap"| CDEK
    MK -->|"AES-256-GCM wrap"| DDEK
    MK -->|"AES-256-GCM wrap"| TOTP
    MK -->|"AES-256-GCM wrap"| TKEY

    CDEK -->|"AES-256-GCM"| PW
    CDEK -->|"AES-256-GCM"| DET
    DDEK -->|"AES-256-GCM"| FILE
    DDEK -->|"AES-256-GCM"| DTITLE
    TKEY -->|"HMAC"| MAC

    EP --> EKDF --> EFILE
```

Every AES-256-GCM value is stored as one blob, `12-byte random IV | ciphertext | 16-byte tag`
(`EncryptionService`), so there are no separate IV columns. The master password itself is
never stored: `vault_user.master_password_hash` is a bcrypt hash used only to check it at
login. Plaintext keys and passwords are `byte[]`/`char[]` and are zeroed after use (a few
paths, such as the reveal response, still hand back a `String`).

**Changing the master password** (`AuthService.changePassword`) takes the `MasterKeyLock`
write lock, then re-wraps in one transaction every value encrypted directly under the master
key: all credential DEKs, all document DEKs, the TOTP secret and the title key. It also sets
a new salt and bcrypt hash. Item text, passwords, titles and `.kvdoc` files sit under the
DEKs, so they are not touched, and the stored `title_mac` values stay valid. Uploads,
renames and credential create/update hold the read lock, so nothing is wrapped under a key
that is being replaced. A new feature that stores another value under the master key must be
re-wrapped there.

The export key is separate on purpose: an export opens in any Kavach vault with its password
and does not depend on this vault's master key. Detail for all of the above:
[ENCRYPTION.md](ENCRYPTION.md).

---

## 5. Spring Security Filter Chain

```mermaid
flowchart LR
    REQ(["Incoming<br/>request"])

    F1["SecurityHeadersFilter<br/>X-Frame-Options: DENY<br/>X-Content-Type-Options: nosniff<br/>Cache-Control: no-store<br/>CSP with per-request style nonce"]
    F2["RateLimitFilter (Bucket4j, per IP, POST only)<br/>login: 5 per 15 min<br/>reveal, export, document content and download:<br/>10 per minute"]
    F3["JwtAuthFilter<br/>cookie kavach-token-profile<br/>valid signature and not expired<br/>sid is the current unlock"]

    CHECK{"Route?"}

    PUBLIC["Public<br/>/api/auth/login, register,<br/>logout, status<br/>swagger-ui, api-docs<br/>everything outside /api (SPA, assets)"]
    PROTECTED["Protected<br/>all other /api/**<br/>(includes change-password, totp/*)"]

    VALID{"Authenticated?"}

    CTRL["Controller"]
    ERR(["401 Unauthorized<br/>ProblemDetail"])
    LIM(["429 Too Many Requests<br/>ProblemDetail"])

    REQ --> F1 --> F2 --> F3 --> CHECK
    F2 -.->|bucket empty| LIM
    CHECK -- public --> PUBLIC --> CTRL
    CHECK -- protected --> PROTECTED --> VALID
    VALID -- yes --> CTRL
    VALID -- "no, expired or revoked" --> ERR
```

- **`SecurityHeadersFilter`** is the only owner of response headers (Spring's own header
  management is disabled). The CSP is `default-src 'self'`, `style-src 'self'
  'nonce-<per request>'`, `img-src 'self' blob:`, `object-src 'none'` and `connect-src 'self'
  https://api.github.com`. The nonce is for the style tag that Radix dialogs inject when they
  lock scrolling: `SpaController` serves `index.html` itself and replaces `__CSP_NONCE__` in
  its `csp-nonce` meta tag. Scripts get no nonce. `blob:` images are for the document viewer
  (section 10), and the GitHub entry is for the manual update check.
- **`RateLimitFilter`** counts every POST to the login path, and to the code-gated paths
  (reveal, export, document open and download). Document restore takes no code and is not
  limited here. Capacities can be changed with `kavach.ratelimit.login.capacity` (default 5)
  and `kavach.ratelimit.otp.capacity` (default 10). The per-user failed-code limit in
  `TotpService` is separate (section 3).
- **`JwtAuthFilter`** reads only this profile's cookie (section 11). A token that is invalid
  or expired is ignored, so the request continues as anonymous. A valid token whose `sid` is
  not the current unlock is also ignored and its cookie is cleared. A valid token
  authenticates the request, and the filter re-issues the cookie so it expires after 10
  minutes of inactivity, not 10 minutes after login.
- **Authorisation** is in `SecurityConfig`: the four `/api/auth` paths above are public;
  `/api/**` otherwise needs authentication, including `/api/auth/change-password` and
  `/api/auth/totp/*`. Anything outside `/api` is public (static files and the SPA routes).
- CSRF protection is off because the cookie is `SameSite=Strict`. Errors, including the 401
  from the filter chain, are RFC 7807 `ProblemDetail` bodies (`GlobalExceptionHandler` for
  controller errors).

---

## 6. Design Patterns - Interaction Map

```mermaid
flowchart TD
    subgraph Frontend["Frontend patterns"]
        SCR["Screens fetch, components render<br/>screens/ and hooks own TanStack Query calls<br/>components/ui holds presentational pieces"]
        CH["Custom hooks<br/>useInactivityWatcher, useClipboard,<br/>usePasswordGenerator, useDocumentAccess,<br/>useVaultHealth, useVaultAttention"]
        DLG["Compound Radix parts<br/>components/ui/Dialog.tsx:<br/>Dialog, DialogTrigger, DialogContent,<br/>DialogTitle, DialogClose<br/>used by OtpModal and the item dialogs"]
        OBS_FE["Observer<br/>useInactivityWatcher listens to input events<br/>and updates the Zustand store"]
        REVEAL["Reveal code flow<br/>OtpModal + useOtpFlow<br/>(names are historical: they take an authenticator code)"]
    end

    subgraph Backend["Backend patterns"]
        FAC["Facade<br/>EncryptionService<br/>hides Cipher and AES-GCM details"]
        SL["Service layer<br/>business logic only in @Service<br/>controllers delegate immediately"]
        REP["Repository<br/>all DB access via<br/>Spring Data JPA repositories"]
        TOTPS["Strategy / adapter<br/>TotpProvider interface<br/>SamstevensTotpProvider"]
        OBS_BE["Observer (Spring events)<br/>AuditEvent with an AuditAction<br/>to AuditLogListener to audit_log"]
        COC["Chain of Responsibility<br/>SecurityHeaders, RateLimit, JwtAuth"]
        BUILD["Builder<br/>Lombok @Builder on entities and DTOs"]
        MAP["Mapper<br/>MapStruct CredentialMapper, AuditLogMapper"]
        LOCK["Read / write lock<br/>MasterKeyLock<br/>password change vs. writes"]
    end

    subgraph Legacy["Legacy, not used by any current flow"]
        L1["NotificationStrategy<br/>EmailNotificationStrategy<br/>LoggingNotificationStrategy"]
        L2["OtpFactory, OtpStore, OtpEntry<br/>(email one-time codes)"]
    end

    SCR --> CH
    CH --> OBS_FE
    SCR -->|TanStack Query| SL
    REVEAL --> SL
    SL --> FAC
    SL --> TOTPS
    SL --> OBS_BE
    SL --> REP
    SL --> LOCK
    COC --> SL
```

Two things worth knowing when reading the `otp` package:

- `OtpController` and `OtpService` are live. They serve `POST /api/credentials/{id}/reveal`
  and call `TotpService`. Only the names are from the email-code era.
- The `notification` package, `OtpFactory`, `OtpStore` and `OtpEntry` are left over from
  that era: nothing in the main source calls them, and the email strategy is only created
  when `spring.mail.host` is set, which no shipped configuration does. They are slated for
  removal in their own change.

---

## 7. Data Flow - Add Credential

```mermaid
flowchart TD
    User(["User<br/>enters credential"])
    ZOD["Zod schema<br/>frontend validation"]
    API["POST /api/credentials<br/>filter chain, then Bean Validation @Valid"]
    CS["CredentialService.create"]
    LOCKR["MasterKeyLock read lock<br/>taken BEFORE the transaction opens"]
    TX["Transaction (TransactionTemplate)"]

    subgraph Encryption["Encryption steps (saveNew)"]
        GEN_DEK["Generate random DEK"]
        ENC_PW["AES-256-GCM<br/>encrypt password with the DEK"]
        ENC_DET["AES-256-GCM<br/>seal title, username, URL, notes, tags<br/>as one JSON blob with the DEK"]
        ENC_DEK["AES-256-GCM<br/>wrap the DEK with the master key<br/>(from SessionKeyStore)"]
        MAC["Title key (made and wrapped on first use)<br/>title_mac = HMAC-SHA256(title key, title)"]
    end

    DB["SQLite<br/>INSERT credential row<br/>unique index on user_id + title_mac"]
    DUP(["409 Conflict<br/>duplicate title (rolled back)"])
    PUB["EventPublisher<br/>AuditEvent CREATE"]
    AUDIT["AuditLogListener<br/>INSERT audit_log"]
    MAP["MapStruct<br/>Entity + details to DTO"]
    OUT(["201 Created<br/>CredentialSummaryDto + Location"])

    User --> ZOD --> API --> CS --> LOCKR --> TX
    TX --> GEN_DEK --> ENC_PW --> ENC_DET --> ENC_DEK --> MAC --> DB
    DB -->|unique violation| DUP
    DB --> PUB --> AUDIT
    AUDIT --> MAP --> OUT
```

- The password, DEK and title key buffers are zeroed in a `finally` block.
- `AuditLogListener` is a plain `@EventListener`, so the audit row is written on the same
  thread, inside the transaction. Only the backup methods are `@Async`.
- Notes use `POST /api/credentials/notes` and the same steps, with the note body in place of
  the password. CSV and export-file imports call the same save routine.
- The master-key read lock is held until the transaction has committed, so a password change
  cannot wrap this DEK under a key that is about to be replaced (section 4).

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
that snapshot references into `<destination>/<profile>/kavach-documents/` (only if absent or of a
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
