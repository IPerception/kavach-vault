# Kavach - Backup and Restore

## What a backup is

With a backup destination set (Settings > Backup destination), Kavach backs up on every
startup and when you click "Back up now":

```
<destination>/kavach-backup-<yyyyMMdd-HHmmss>.db   consistent snapshot of kavach.db (newest 5 kept)
<destination>/kavach-documents/<fileId>.kvdoc       encrypted document files (additive mirror)
```

Documents are copied only when new, and a mirror file is removed only when none of the 5
kept database backups (nor the live database) refers to it. Deleting a document therefore
leaves its backup copy until it rotates out of the 5 kept backups. Everything in the
destination is ciphertext; a backup opens only with the master password (and the
authenticator code) that were current when that backup was made.

## Restore one document

If a document shows "File missing" (for example its `.kvdoc` was deleted by hand), open
Documents and click Restore on that row. Kavach copies the file from `kavach-documents/`,
checks that it decrypts, and puts it back. The messages mean:

- "No backup folder is set": choose a destination in Settings first.
- "No copy of this document was found in your backups": the file was never backed up.
- "The backup copy ... is damaged": the mirror copy fails its integrity check.

## Full restore (lost or damaged vault)

1. Quit Kavach.
2. In `~/.kavach/` delete `kavach.db-wal` and `kavach.db-shm` if present (stale write-ahead
   files from the old database must not be applied to the restored one).
3. Copy the chosen `kavach-backup-<timestamp>.db` over `kavach.db`.
4. Start Kavach and unlock with the master password that was current when that backup was
   made, and a code from the authenticator entry that was current then.
5. Bring the document files back, either:
   - open Documents and click Restore on each row flagged "File missing", or
   - bulk copy `<destination>/kavach-documents/*.kvdoc` into `~/.kavach/documents/`
     (then restart Kavach so the list is recomputed).

The `.kvdoc` files survive master password changes unchanged, so the mirror stays valid
across them. Files Kavach finds in `documents/` that no database row refers to are moved
to `documents/orphaned/` on startup, never deleted; clear that folder by hand once you are
sure you do not need it.
