import client from './client'

export interface BackupSettings {
  /** Saved destination folder, '' when automatic backups are off. */
  destination: string
  /** Where backups actually go: the destination plus this profile's subfolder; absent when off. */
  folder?: string
  /** Local time (no zone) of the newest kavach-backup-*.db there; absent when there is none. */
  lastBackupAt?: string
}

export const getBackupDestination = () =>
  client.get<BackupSettings>('/settings/backup').then((r) => r.data)

export const setBackupDestination = (destination: string) =>
  client.put('/settings/backup', { destination })

export const clearBackupDestination = () =>
  client.delete('/settings/backup')

export interface BackupResult {
  path: string
  documentsCopied: number
  documentsMissing: number
}

export const runBackupNow = () =>
  client.post<BackupResult>('/settings/backup/run').then((r) => r.data)
