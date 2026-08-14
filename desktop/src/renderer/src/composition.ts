import type {
  AuthGateway,
  CommandChannel,
  LiveChannel,
  NotesRepository,
  PatientRepository,
  PresenceMonitor,
  SessionIndexWriter,
  SessionRepository
} from '@application/ports'
import { FirebaseAuthGateway } from '@infrastructure/firebase/FirebaseAuthGateway'
import { FirestorePatientRepository } from '@infrastructure/firebase/FirestorePatientRepository'
import { FirestoreSessionRepository } from '@infrastructure/firebase/FirestoreSessionRepository'
import {
  RtdbCommandChannel,
  RtdbSessionIndexWriter
} from '@infrastructure/firebase/RtdbCommandChannel'
import { RtdbLiveChannel } from '@infrastructure/firebase/RtdbLiveChannel'
import { FirestoreNotesRepository } from '@infrastructure/firebase/FirestoreNotesRepository'
import { RtdbPresenceMonitor } from '@infrastructure/firebase/RtdbPresenceMonitor'

/**
 * The composition root: the single place adapters are bound to ports.
 *
 * This is the only module that knows both sides. Everywhere else depends on the interface, so
 * swapping an implementation — an emulator-backed gateway for tests, a relayed video transport
 * instead of a direct one — is a change here and nowhere else.
 */
export interface Dependencies {
  readonly auth: AuthGateway
  readonly patients: PatientRepository
  readonly sessions: SessionRepository
  readonly live: LiveChannel
  readonly commands: CommandChannel
  readonly presence: PresenceMonitor
  readonly notes: NotesRepository
  readonly sessionIndex: SessionIndexWriter
}

let dependencies: Dependencies | null = null

export function deps(): Dependencies {
  dependencies ??= {
    auth: new FirebaseAuthGateway(),
    patients: new FirestorePatientRepository(),
    sessions: new FirestoreSessionRepository(),
    live: new RtdbLiveChannel(),
    commands: new RtdbCommandChannel(),
    presence: new RtdbPresenceMonitor(),
    notes: new FirestoreNotesRepository(),
    sessionIndex: new RtdbSessionIndexWriter()
  }
  return dependencies
}

/** Test seam: replaces the bound adapters. Never called by application code. */
export function overrideDependencies(replacement: Dependencies): void {
  dependencies = replacement
}
