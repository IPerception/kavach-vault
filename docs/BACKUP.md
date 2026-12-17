# Kavach - Backup and Restore

A backup is the full copy of one vault, documents included. **Export vault** in Settings is
different: one file with passwords and notes only, locked with its own password, that imports
into any Kavach vault. Use backups to recover a vault, and an export to move items to another
vault or profile. See "Export files" in [ENCRYPTION.md](ENCRYPTION.md).

## What a backup is

With a backup destination set (Settings > Backup destination), Kavach backs up on every
startup and when you click "Back up now":

```
<folder>/kavach-backup-<yyyyMMdd-HHmmss>.db   consistent snapshot of kavach.db (newest 5 kept)
<folder>/kavach-documents/<fileId>.kvdoc       encrypted document files (additive mirror)
<folder>/kavach-vault-id.txt                   owner marker (see below)
```

`<folder>` is the destination you chose plus a subfolder named after the profile:
`<destination>/<profile>/`. Profiles can therefore share one destination without pruning
each other's backups. Settings shows the folder backups really go into. (A Kavach started
with an explicit `kavach.data.dir` has no profile and backs up into the destination itself.)
The chosen destination is stored per profile in
`~/.kavach/profiles/<profile>/backup-destination.txt`.

**Owner marker.** The first successful backup writes `kavach-vault-id.txt` into the folder,
holding the vault's id. Kavach refuses to back up into, or to choose, a folder whose marker
names a different vault, and deletes nothing: "This folder holds another Kavach vault's
backups (for example from a vault that was reset). Choose a different folder." This also
happens after a vault reset (a reset creates a new vault id), so the old profile subfolder
is refused. Choose another destination, or rename or remove the old subfolder by hand
if you no longer need those backups. A folder with no marker is claimed on its first backup.

Documents are copied only when new, and a mirror file is removed only when none of the 5
kept database backups (nor the live database) refers to it. Deleting a document therefore
leaves its backup copy until it rotates out of the 5 kept backups. What is encrypted
in the vault is encrypted in the backup too. A backup opens only with the master password (and the
authenticator code) that were current when that backup was made.

## Backups made before 1.9.0

Before 1.9.0, item titles, usernames, URLs, tags and the notes field were plain text in the
database, so backups made by earlier versions show them to anyone who opens the file. 1.9.0
encrypts them at the first unlock after the upgrade; until then the startup backup is held
back, so no new backup contains them. Old backups are not deleted automatically, so a
pre-upgrade backup stays available as a way back (1.9.0 changes the database in a way older
versions cannot read). They rotate out as new backups are made: after 5 more backups (startups
or "Back up now") none are left. Delete them by hand sooner if you prefer, along with any
copies you made elsewhere.

Restoring a pre-1.9.0 backup into a profile works: the next start and unlock convert it again.

## Restore one document

If a document shows "File missing" (for example its `.kvdoc` was deleted by hand), open
Documents and click Restore on that row. Kavach copies the file from `kavach-documents/`,
checks that it decrypts, and puts it back. The messages mean:

- "No backup folder is set": choose a destination in Settings first.
- "No copy of this document was found in your backups": the file was never backed up.
- "The backup copy ... is damaged": the mirror copy fails its integrity check.

## Full restore (lost or damaged vault)

Restore into the profile's own folder; other profiles are unaffected. Below,
`<profile folder>` is `~/.kavach/profiles/<profile>/` and `<folder>` is the backup folder
described above (`<destination>/<profile>/`).

1. Quit that profile (tray > Exit).
2. In `<profile folder>` delete `kavach.db-wal` and `kavach.db-shm` if present (stale write-ahead
   files from the old database must not be applied to the restored one).
3. Copy the chosen `<folder>/kavach-backup-<timestamp>.db` over `<profile folder>/kavach.db`.
4. Start Kavach with that profile (`Kavach.exe --profile=<profile>`, or pick it) and unlock with the master password that was current when that backup was
   made, and a code from the authenticator entry that was current then.
5. Bring the document files back, either:
   - open Documents and click Restore on each row flagged "File missing", or
   - bulk copy `<folder>/kavach-documents/*.kvdoc` into `<profile folder>/documents/`
     (then restart Kavach so the list is recomputed).

If the profile folder is gone entirely, create a profile with the same name first
(`Kavach.exe --new-profile=<profile>`, then exit it), so the folder and its
`profile.properties` exist, and then follow the steps above. The restored vault keeps its
original vault id, so the backup folder marker still matches.

The `.kvdoc` files survive master password changes unchanged, so the mirror stays valid
across them. Files Kavach finds in `documents/` that no database row refers to are moved
to `documents/orphaned/` on startup, never deleted; clear that folder by hand once you are
sure you do not need it.

## Whole-profile snapshot (script)

`scripts/backup-kavach.ps1` is a separate, manual copy of one profile's whole data folder
(database, WAL files, encrypted documents, `profile.properties`, `backup-destination.txt`) into
a verified zip. It needs `-Profile <name>` (a folder under `~/.kavach/profiles`), or `-DataDir`
for a Kavach started with an explicit `kavach.data.dir`. It never copies other profiles or the
shared TLS certificate in `~/.kavach`, and refuses to run while that profile is open.

```powershell
.\scripts\backup-kavach.ps1 -Profile Anita -Destination D:\Backups\Kavach
```

To restore, close the profile, rename its folder (for example `Anita.old`), extract the zip into
a new `~/.kavach/profiles/Anita`, delete `MANIFEST.sha256` from it, then start Kavach.
