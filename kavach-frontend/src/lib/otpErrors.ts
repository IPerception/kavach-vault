// Messages for the TOTP outcomes shared by every code entry (credential reveal, document
// open and download). The backend answers 401 for a wrong code, 401 with code
// CODE_ALREADY_USED for a valid code that was already accepted (codes are single use), and
// 429 once too many wrong codes were entered.
export const CODE_ALREADY_USED_MESSAGE = 'This code was already used. Wait for the next one.'
export const TOO_MANY_CODES_MESSAGE = 'Too many wrong codes. Try again in a few minutes.'
export const INVALID_CODE_MESSAGE = 'Invalid code'

/** The message for a code-related failure, or null when the status/code is not one. */
export function otpErrorMessage(status: number | undefined, code: string | undefined): string | null {
  if (status === 401 && code === 'CODE_ALREADY_USED') return CODE_ALREADY_USED_MESSAGE
  if (status === 429) return TOO_MANY_CODES_MESSAGE
  return null
}
