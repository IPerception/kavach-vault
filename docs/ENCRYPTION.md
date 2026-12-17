# Kavach - Encryption Design

This document explains how Kavach encrypts and decrypts credentials, why a two-level
key hierarchy is used, and what happens during a master password change.

---

## The Problem: Why Not Encrypt Everything With the Master Key Directly?

Imagine all 50 credentials are encrypted directly with your master key.
You change your master password. Now you must re-encrypt all 50 passwords with the
new key. This is slow, and if anything fails halfway (power cut, crash), some
passwords are encrypted with the old key and some with the new one - the vault is
in a corrupt, unrecoverable state.

The two-level key hierarchy solves this. The master key never touches the password
directly. It only encrypts a small intermediate key called the DEK (Data Encryption
Key). Changing the master password means re-encrypting the DEKs (tiny, fast) - not
the passwords themselves.

---

## Algorithms Used

| Operation         | Algorithm                        | Why                                              |
|-------------------|----------------------------------|--------------------------------------------------|
| Key derivation    | PBKDF2WithHmacSHA256, 600k iters | Makes brute-force of master password expensive   |
| Encryption        | AES-256-GCM                      | Authenticated encryption - detects tampering     |
| OTP comparison    | MessageDigest.isEqual()          | Constant-time - prevents timing attacks          |
| Password hashing  | BCrypt                           | Slow hash suitable for login credential storage  |

**Why AES-GCM and not AES-CBC?**
AES-GCM provides authenticated encryption. If anyone flips a bit in an encrypted
field on disk (accidental corruption or deliberate tampering), decryption throws
an AEADBadTagException instead of silently returning garbage. The vault detects
tampered data before showing it to you.

---

## Key Hierarchy

```
Master Password (char[])
    |
    | PBKDF2WithHmacSHA256
    | 600,000 iterations
    | random salt (stored in vault_user.pbkdf2_salt)
    v
Master Key - byte[32] (RAM only, never written to disk)
    |
    | AES-256-GCM + random IV1
    v
dek_encrypted (stored in credential.dek_encrypted)


DEK - byte[32] (RAM only, ephemeral - zeroed after each use)
    |
    | AES-256-GCM + random IV2
    v
encrypted_password (stored in credential.encrypted_password)


Plaintext Password (char[], RAM only, shown for 60s then zeroed)
```

The master key and DEK are never written to disk. They exist in RAM only during
active operations and are explicitly zeroed (not just garbage-collected) when done.

---

## Concrete Example: Storing a "Gmail" Credential

**Input:** master password = "correct-horse-battery", password to store = "myGmailPass123"

### Step 1 - Derive the Master Key (happens on every login)

```
Input  : "correct-horse-battery" + pbkdf2_salt (from vault_user table)
Process: PBKDF2WithHmacSHA256, 600,000 iterations
Output : Master Key = [a3 f1 9c 02 ... 7e b4]  (32 bytes, stored in SessionKeyStore)
```

The salt is different for every Kavach installation. Two users with the same master
password will produce different master keys because their salts differ.

### Step 2 - Generate a random DEK for this credential

```
Input  : SecureRandom
Output : DEK = [55 d2 8a 11 ... c3 09]  (32 bytes, unique per credential)
```

Every credential gets its own unique DEK. Even if two credentials happen to have the
same password, their ciphertexts will be completely different because the DEKs differ.

### Step 3 - Encrypt the password with the DEK

```
Input  : "myGmailPass123" + DEK + random IV2
Process: AES-256-GCM
Output : encrypted_password = [e3 91 5c ... | b7 4f a1 ... | auth-tag(16)]
                               ^-- IV2(12)    ^-- ciphertext   ^-- GCM tag
```

IV2 is prepended to the ciphertext inside the blob. There is no separate IV column.

### Step 4 - Encrypt the DEK with the Master Key

```
Input  : DEK + Master Key + random IV1
Process: AES-256-GCM
Output : dek_encrypted = [12 7b 44 ... | 9a 03 cc ... | auth-tag(16)]
                          ^-- IV1(12)    ^-- ciphertext   ^-- GCM tag
```

IV1 is prepended to the ciphertext inside the blob, same pattern as step 3.

### What is written to the database

```
credential row:
  purpose            = "Gmail"
  username           = "john@gmail.com"
  encrypted_password = [IV2(12) | ciphertext | tag(16)]   -- self-contained blob
  dek_encrypted      = [IV1(12) | ciphertext | tag(16)]   -- self-contained blob
```

The plaintext password and the raw DEK are never written to disk.
They are zeroed in RAM as soon as the encrypt operation completes.

---

## Retrieving a Password (the Reveal Flow)

The process is the exact reverse of storage:

```
1. OTP validated (see ARCHITECTURE.md - Credential Reveal Flow)

2. Read dek_encrypted blob from DB (IV1 is the first 12 bytes of the blob)
   Decrypt with Master Key  ->  DEK  (back in RAM)

3. Read encrypted_password blob from DB (IV2 is the first 12 bytes of the blob)
   Decrypt with DEK         ->  "myGmailPass123"  (back in RAM)

4. Send plaintext to frontend
   - Displayed for 60 seconds, then auto-cleared from the DOM
   - Clipboard copy auto-clears after 30 seconds

5. Zero DEK bytes in RAM immediately after step 3
```

If decryption detects a tampered auth tag at any step, AEADBadTagException is thrown
and nothing is returned to the frontend.

---

## Master Password Change

This is where the two-level hierarchy proves its value.

**Scenario:** changing from "correct-horse-battery" to "new-super-secret-pass"

```
Old Master Key: [a3 f1 9c 02 ... 7e b4]   (derived from old password + old salt)
New Master Key: [f7 2a 04 d1 ... 89 3c]   (derived from new password + NEW salt)
```

A new salt is generated so that the new master key bears no mathematical relationship
to the old one, even if the password is similar.

**For each credential**, `AuthService.changePassword` does the following in one transaction
(holding the `MasterKeyLock` write lock):

```
1. Decrypt dek_encrypted with OLD Master Key  ->  DEK  (in RAM)
2. Re-encrypt DEK with NEW Master Key         ->  new dek_encrypted
3. Update credential row: set dek_encrypted = new value
4. Zero DEK bytes in RAM
```

**The encrypted_password column is never touched.**
The actual password bytes on disk do not change at all.

```
Before change:                        After change:
  encrypted_password = [b7 4f a1]      encrypted_password = [b7 4f a1]  <- unchanged
  dek_encrypted      = [9a 03 cc]      dek_encrypted      = [c2 88 f3]  <- new
```

**What if something fails mid-way?**
Because the entire operation runs inside @Transactional, any failure (crash, exception)
causes a full rollback. Every credential stays encrypted with the old key.
There is no partial migration state.

**After the re-encryption completes:**
- vault_user.master_password_hash is updated to the new BCrypt hash
- vault_user.pbkdf2_salt is updated to the new salt
- The new master key replaces the old one in SessionKeyStore; the session stays unlocked

Item text (titles, usernames, URLs, notes, tags) is under each item's own DEK, so like the
password it is never touched. The only other values re-wrapped are document DEKs, the TOTP
secret and the title key (see "Item text" below).

---

## What "Zeroing" Means and Why It Matters

Java Strings are immutable and interned - once created, a String containing a password
can linger in the heap for an unpredictable amount of time until the garbage collector
decides to collect it. During that window, a heap dump or memory scraper could extract it.

Kavach uses char[] and byte[] for all secrets instead of String. Arrays are mutable,
so the values can be overwritten with zeroes immediately after use:

```java
Arrays.fill(masterKey, (byte) 0);   // key bytes become 0x00 0x00 0x00 ...
Arrays.fill(password, '\0');        // char array becomes null chars
```

This does not guarantee the bytes cannot be read (the OS or JVM may have already
copied the memory page), but it closes the window significantly.

SessionKeyStore.clear() is called on every exit path:
- Normal logout
- Auto-lock after 10 minutes of inactivity
- JVM shutdown hook (catches SIGTERM / window close)

---

## Summary: What Is Stored Where

| Data                  | Where             | Form                          |
|-----------------------|-------------------|-------------------------------|
| Master password       | Nowhere           | Never stored                  |
| Master key            | RAM only          | byte[], zeroed on lock/logout |
| PBKDF2 salt           | vault_user table  | Plain bytes (not secret)      |
| BCrypt hash           | vault_user table  | For login verification only   |
| DEK                   | RAM only          | byte[], zeroed after each use |
| encrypted DEK         | credential table  | AES-256-GCM ciphertext        |
| Plaintext password    | RAM only          | char[], cleared after 60s     |
| Encrypted password    | credential table  | AES-256-GCM ciphertext        |
| Item text (title, username, URL, notes, tags) | credential.details_encrypted | AES-256-GCM under the item DEK, padded to 64 bytes |
| Title MAC             | credential.title_mac | HMAC-SHA256 under the title key |
| Title key             | vault_user.title_key_encrypted | Wrapped by the master key |
| SMTP credentials      | app_config table  | AES-256-GCM ciphertext        |
| Document file         | documents/<id>.kvdoc | AES-256-GCM ciphertext (own DEK) |
| Document title        | document table    | AES-256-GCM ciphertext (document DEK) |
| Document DEK          | document table    | Wrapped by the master key     |
| Export file           | Where you save it | AES-256-GCM ciphertext (key from the export password) |
| Document mime type, size | document table | Plain (the size is visible from the file length anyway) |

## Documents

Documents use the same two-level hierarchy as credentials, with one DEK per document:

```
Master Key + IV1 -> AES-256-GCM -> wrapped document DEK (document.dek_encrypted)
Document DEK + IV2 -> AES-256-GCM -> the file (documents/<fileId>.kvdoc)
Document DEK + IV3 -> AES-256-GCM -> the title (document.title_encrypted)
```

- The title is encrypted under the document's own DEK, not the master key, so a master
  password change re-wraps only `dek_encrypted` (the `.kvdoc` files and titles are not
  touched). Listing documents unwraps each DEK once and decrypts a short title.
- `mime_type` and `size_bytes` are plaintext columns. The original file name is never stored.
- With one random DEK per document, no associated data is needed: a `.kvdoc` swapped under
  another row fails the GCM tag check under that row's DEK.
- Encryption is single-shot AES-GCM (the whole file in memory), which bounds files to 50 MB
  and the packaged JVM runs with a 512 MB heap for it. Buffers holding plaintext are zeroed
  in `finally` blocks.
- Plaintext never touches disk: multipart uploads stay in memory (the spool threshold is above
  the size limit), and the browser holds decrypted bytes only as an in-memory Blob.
- Backups contain the wrapped DEKs and the encrypted titles, so a backup restores only
  with the master password (and TOTP secret) that were current when it was made.

## Export files

An export holds the vault's passwords and notes (not documents) under a password chosen at
export time, so it opens in any Kavach vault and master password changes do not affect it:

```
Export Password + Salt -> PBKDF2WithHmacSHA256 (600k iterations) -> Export Key
Export Key + IV -> AES-256-GCM -> the entries, as JSON
```

```json
{ "version": 2, "kdf": "PBKDF2WithHmacSHA256", "iterations": 600000,
  "salt": "<base64, 16 random bytes>", "data": "<base64 of IV | ciphertext | tag>" }
```

- **Exporting needs an authenticator code.** Whoever exports chooses the password, so without
  a code anyone at an unlocked vault could export everything and read it, getting round the
  code each reveal needs. The code is checked before anything is decrypted.
- The export password follows the master password's strength rule, because a stolen file can be
  attacked offline. It is never stored and cannot be recovered.
- Nothing about the contents (titles, count) is outside `data`. Changing the salt or the
  iteration count gives a different key, so the GCM tag check fails and the header needs no
  separate authentication.
- Import accepts 600,000 to 2,000,000 iterations only: no weakening, and a crafted file cannot
  tie up the CPU. A wrong password and a damaged file give the same message.
- The whole file is checked before any row is written. Imported items get new DEKs wrapped by
  the importing vault's master key. Items whose title already exists are skipped. Favourites
  and password age are kept.
- Version 1 files (Kavach 1.7.0 and earlier) were encrypted directly under the vault's master
  key. They still import, but only into the vault that made them and only until its master
  password changes.

## Item text

Since 1.9.0 an item's title, username, URL, notes and tags are one JSON blob, padded with
spaces to a multiple of 64 bytes and encrypted under the item's own DEK
(`credential.details_encrypted`, `ItemDetailsCipher`). Using the DEK ties the text to its
password: a blob moved onto another row fails the GCM check, and a master password change only
re-wraps DEKs. When a password edit makes a new DEK, the text is re-sealed under it.

Titles must stay unique (an import skips existing titles; a duplicate is a 409), so each row
also stores `title_mac` = HMAC-SHA256(title key, exact UTF-8 title) under a unique index on
(user_id, title_mac). Matching is exact, as before: case and spaces count. The title key is 32
random bytes per vault, wrapped by the master key in `vault_user.title_key_encrypted` and
re-wrapped by `changePassword`; the MACs themselves never change. Across backups of one vault
the MAC shows that the same title exists in both; across vaults nothing.

Left plain on purpose: item type, favourite flag, created / updated / password-changed dates,
row ids and blob sizes. They show how many items there are and when they changed, not which
accounts they are.

**Upgrade from plain columns.** Changeset 014 (startup, one transaction) copies the old
columns into a holding table `credential_plain`, drops them, and adds the new columns; no key
exists yet. The first unlock (`ItemTextConversion`, called by `AuthService.login` before the
session starts) encrypts each held row in one transaction, opens it again and compares, then
deletes the held copy. A failure rolls everything back and the unlock returns 503 with nothing
changed; the next unlock retries. A row whose DEK no longer opens (already unrevealable) keeps
its held copy and its plain title, and is retried at each unlock. Then the database file is
rewritten (`VACUUM`, then `PRAGMA wal_checkpoint(TRUNCATE)`, measured to be what removes the
freed pages) and `vault_user.plaintext_scrubbed` is set; a blocked rewrite is retried at the
next unlock. The startup backup waits until that first unlock (see BACKUP.md). Kavach 1.8.0 and
earlier cannot use a converted database: they unlock but item calls fail, and nothing on disk
changes.
