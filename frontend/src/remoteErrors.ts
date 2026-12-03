import { t, type MessageKey } from './i18n'
import type { RemoteReply } from './types'
const errors: Record<string, MessageKey> = {
  invalid: 'nameOrAddress', missing: 'deviceMissing', busy: 'activeElsewhere', not_connected: 'notConnected',
  password_required: 'passwordRequired', auth_failed: 'shareAuthFailed', version_mismatch: 'shareVersionMismatch',
  fingerprint_changed: 'fingerprintChanged', trust_store: 'trustStoreError', connection_lost: 'connectionLost',
  session_timeout: 'sessionTimeout', cancelled_session: 'cancelledSession', python_start: 'pythonStart', cancelled: 'cancel', unsupported: 'unsupported',
  local_missing: 'localMissing', clipboard_empty: 'clipboardEmpty', local_error: 'localError',
  desktop_closed: 'desktopClosed', frame_too_large: 'frameTooLarge', response_too_large: 'frameTooLarge',
}
export function remoteMessage(reply: RemoteReply): string {
  const key = errors[reply.error || '']
  return key ? t(key) : (reply.detail || t('remoteOperationFailed'))
}
