import type { DevicePresence } from '@domain/clinic'

/**
 * Whether the relay is alive, shown permanently and quietly.
 *
 * A dead relay is the one fault that makes everything else on screen a lie, so this is never
 * hidden behind a menu — but it is also not allowed to shout while it is healthy.
 */
export function DeviceStatus({
  presence
}: {
  readonly presence: DevicePresence | null
}): JSX.Element {
  if (presence === null) {
    return (
      <span className="pill" title="No phone has ever bound to this account">
        <span className="dot" />
        No relay
      </span>
    )
  }

  if (!presence.online) {
    return (
      <span className="pill crit">
        <span className="dot" />
        Phone offline
      </span>
    )
  }

  return (
    <>
      <span className="pill ok">
        <span className="dot" />
        Phone online
      </span>
      <span className={presence.watchReachable ? 'pill ok' : 'pill crit'}>
        <span className="dot" />
        {presence.watchReachable ? 'Watch ready' : 'Watch unreachable'}
      </span>
    </>
  )
}
