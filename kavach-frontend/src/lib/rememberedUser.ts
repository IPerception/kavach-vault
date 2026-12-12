import { useEffect } from 'react'
import { useQuery } from '@tanstack/react-query'
import { getVaultStatus } from '../api/auth'

// The lock screen greets the last user and skips the username field. That name is kept per
// VAULT, keyed by the non-secret vaultId from /api/auth/status: localStorage is per origin,
// and several vaults (a test data dir, a reset vault) can be served from the same
// https://localhost:8080. A single global key greeted the wrong user with no way to type
// another name.
const PREFIX = 'kavach_username:'
/** The pre-1.4.1 global key; ignored and removed, so the next unlock asks once. */
const LEGACY_KEY = 'kavach_username'

export function rememberedUsername(vaultId: string | undefined): string {
  if (!vaultId) return ''
  return localStorage.getItem(PREFIX + vaultId) ?? ''
}

export function rememberUsername(vaultId: string | undefined, username: string): void {
  localStorage.removeItem(LEGACY_KEY)
  if (!vaultId || !username) return
  localStorage.setItem(PREFIX + vaultId, username)
}

// The page title is "Kavach - <profile>" when Kavach runs with profiles, so browser tabs of
// different profiles are told apart; otherwise the title index.html ships with stays.
const BASE_TITLE = document.title

export function useProfileTitle(profile: string | null | undefined): void {
  useEffect(() => {
    document.title = profile ? `Kavach - ${profile}` : BASE_TITLE
  }, [profile])
}

/** The vault status App already loads (same query key, so this reads the cache). */
export function useVaultStatus() {
  return useQuery({ queryKey: ['vault-status'], queryFn: getVaultStatus, retry: false })
}
