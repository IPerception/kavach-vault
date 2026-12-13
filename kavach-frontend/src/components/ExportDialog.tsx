import { useState } from 'react'
import { Download } from 'lucide-react'
import { exportVault } from '../api/credentials'
import { documentErrorMessage } from '../api/documents'
import { saveBlob } from '../lib/download'
import { Button } from './ui/Button'
import { Input } from './ui/Input'
import { Dialog, DialogClose, DialogContent, DialogDescription, DialogTitle } from './ui/Dialog'
import { PasswordStrengthMeter } from './PasswordStrengthMeter'

interface ExportDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
}

const PASSWORD_RULES = 'Must be at least 12 characters and contain uppercase, lowercase, digit, and special character.'

/** Same rule as the backend: accented letters are letters, not special characters. */
function isStrong(p: string) {
  return p.length >= 12 && /\p{Ll}/u.test(p) && /\p{Lu}/u.test(p) && /\p{Nd}/u.test(p) && /[^\p{L}\p{Nd}]/u.test(p)
}

/**
 * Export passwords and notes under a password chosen here, so the file opens in any Kavach
 * vault. Needs an authenticator code (a code works only once). The typed values live only in
 * this component's state and are cleared when the dialog closes.
 */
export function ExportDialog({ open, onOpenChange }: ExportDialogProps) {
  const [password, setPassword] = useState('')
  const [repeat, setRepeat] = useState('')
  const [code, setCode] = useState('')
  const [passwordError, setPasswordError] = useState<string | null>(null)
  const [repeatError, setRepeatError] = useState<string | null>(null)
  const [codeError, setCodeError] = useState<string | null>(null)
  const [exporting, setExporting] = useState(false)

  const clear = () => {
    setPassword('')
    setRepeat('')
    setCode('')
    setPasswordError(null)
    setRepeatError(null)
    setCodeError(null)
  }

  const handleOpenChange = (next: boolean) => {
    if (!next) clear()
    onOpenChange(next)
  }

  const handleSubmit = async () => {
    setPasswordError(isStrong(password) ? null : PASSWORD_RULES)
    setRepeatError(password === repeat ? null : 'Passwords do not match')
    setCodeError(code.trim() ? null : 'Enter the 6-digit code from your authenticator app')
    if (!isStrong(password) || password !== repeat || !code.trim()) return

    setExporting(true)
    try {
      const payload = await exportVault(password, code.trim())
      saveBlob(
        new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' }),
        `kavach-export-${new Date().toISOString().slice(0, 10)}.json`,
      )
      handleOpenChange(false)
    } catch (err: unknown) {
      // A code is single use, so it is cleared; the passwords stay so only the code is retyped.
      setCode('')
      setCodeError(await documentErrorMessage(err))
    } finally {
      setExporting(false)
    }
  }

  return (
    <Dialog open={open} onOpenChange={handleOpenChange}>
      <DialogContent>
        <DialogTitle className="flex items-center gap-2 pr-8 text-base font-semibold text-text">
          <Download size={16} className="text-accent-text" aria-hidden="true" />
          Export vault
        </DialogTitle>
        <DialogDescription className="mt-2 text-sm text-soft">
          Saves your passwords and notes in a file locked with an export password you choose. The file opens in
          any Kavach vault with that password. Documents are not included: use Backup destination for those.
        </DialogDescription>

        <form
          className="mt-5 space-y-3"
          onSubmit={(e) => {
            e.preventDefault()
            void handleSubmit()
          }}
        >
          <div>
            <Input
              label="Export password"
              id="export-password"
              type="password"
              mono
              autoComplete="new-password"
              autoFocus
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              error={passwordError ?? undefined}
            />
            <PasswordStrengthMeter password={password} />
          </div>
          <Input
            label="Repeat export password"
            id="export-password-repeat"
            type="password"
            mono
            autoComplete="new-password"
            value={repeat}
            onChange={(e) => setRepeat(e.target.value)}
            error={repeatError ?? undefined}
          />
          <Input
            label="Authenticator code"
            id="export-code"
            type="text"
            mono
            inputMode="numeric"
            maxLength={6}
            autoComplete="one-time-code"
            hint="Each code works only once."
            value={code}
            onChange={(e) => setCode(e.target.value)}
            error={codeError ?? undefined}
          />
          <p className="text-xs text-muted">
            If you lose this password, the file cannot be opened. Kavach does not keep it.
          </p>
          <div className="flex justify-end gap-2">
            <DialogClose asChild>
              <Button variant="secondary" type="button">
                Cancel
              </Button>
            </DialogClose>
            <Button type="submit" loading={exporting}>
              Export
            </Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  )
}
