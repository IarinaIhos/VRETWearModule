import type {
  AuthGateway,
  LiveChannel,
  NotesRepository,
  PatientRepository,
  PhoneCommandChannel,
  PresenceMonitor,
  SessionIndexWriter,
  SessionRepository,
  VrCommandChannel,
  VrGateway
} from '@application/ports'
import { FirebaseAuthGateway } from '@infrastructure/firebase/FirebaseAuthGateway'
import { FirestorePatientRepository } from '@infrastructure/firebase/FirestorePatientRepository'
import { FirestoreSessionRepository } from '@infrastructure/firebase/FirestoreSessionRepository'
import {
  RtdbPhoneCommandChannel,
  RtdbSessionIndexWriter,
  RtdbVrCommandChannel
} from '@infrastructure/firebase/RtdbCommandChannel'
import { RtdbLiveChannel } from '@infrastructure/firebase/RtdbLiveChannel'
import { FirestoreNotesRepository } from '@infrastructure/firebase/FirestoreNotesRepository'
import { RtdbPresenceMonitor } from '@infrastructure/firebase/RtdbPresenceMonitor'
import { RtdbVrGateway } from '@infrastructure/firebase/RtdbVrGateway'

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
  readonly phoneCommands: PhoneCommandChannel
  readonly vrCommands: VrCommandChannel
  readonly presence: PresenceMonitor
  readonly notes: NotesRepository
  readonly sessionIndex: SessionIndexWriter
  readonly vr: VrGateway
}

let dependencies: Dependencies | null = null

export function deps(): Dependencies {
  dependencies ??= {
    auth: new FirebaseAuthGateway(),
    patients: new FirestorePatientRepository(),
    sessions: new FirestoreSessionRepository(),
    live: new RtdbLiveChannel(),
    phoneCommands: new RtdbPhoneCommandChannel(),
    vrCommands: new RtdbVrCommandChannel(),
    presence: new RtdbPresenceMonitor(),
    notes: new FirestoreNotesRepository(),
    sessionIndex: new RtdbSessionIndexWriter(),
    vr: new RtdbVrGateway()
  }
  return dependencies
}

/** Test seam: replaces the bound adapters. Never called by application code. */
export function overrideDependencies(replacement: Dependencies): void {
  dependencies = replacement
}
