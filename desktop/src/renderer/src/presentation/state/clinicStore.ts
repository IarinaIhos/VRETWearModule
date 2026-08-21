import { create } from 'zustand'

import type { Patient, PatientDraft } from '@domain/clinic'
import { isLocked, stageOf, type Stage } from '@domain/controls'
import type { Session, SessionReport } from '@domain/session'
import { deps } from '../../composition'

/**
 * Navigation and the clinical read model.
 *
 * Routing is a discriminated union rather than a router library: the console has a handful of
 * views and no URLs to be addressable by, so a dependency that exists to map paths to
 * components would be carrying weight it never earns here.
 */
export type View =
  | { readonly name: 'patients' }
  | { readonly name: 'patient'; readonly patientId: string }
  | { readonly name: 'session'; readonly sessionId: string }
  /** Always carries its session: a live view with no named patient is not a clinical view. */
  | { readonly name: 'live'; readonly sessionId: string }

interface ClinicState {
  readonly view: View
  readonly patients: readonly Patient[]
  readonly selectedPatient: Patient | null
  readonly sessions: readonly Session[]
  readonly report: SessionReport | null
  readonly isLoading: boolean
  readonly error: string | null
  /**
   * The session the therapist's phone is bound to.
   *
   * Seeded from the therapist record at sign-in and updated when this console starts a session.
   * Not yet a live subscription, so a session started from another console would not appear
   * here until reload — worth turning into a document listener once more than one console is
   * realistic.
   */
  readonly activeSessionId: string
  /**
   * Which patient the bound session belongs to, when known.
   *
   * Not derivable from the session history list: a session that has been created but not yet
   * started carries no `startedAt`, so it is absent from that ordered query entirely. Empty
   * when the console was reopened mid-session and has only the id from the therapist record.
   */
  readonly activeSessionPatientId: string
  /**
   * The bound session's stage.
   *
   * A binding is not a running session: `activeSessionId` stays set after a session stops, so
   * treating its mere presence as "running" puts a false claim in the header. Only the
   * document's own phase can answer that.
   */
  readonly activeStage: Stage

  readonly loadPatients: (therapistId: string) => Promise<void>
  /**
   * Adds a patient and puts them at the top of the caseload.
   *
   * Reports its outcome as a value rather than by setting `error`, because the dialog that
   * calls it is on top of the list: a failure written to the shared error banner would be
   * rendered underneath the very dialog the clinician is looking at.
   */
  readonly addPatient: (draft: PatientDraft, therapistId: string) => Promise<AddPatientOutcome>
  readonly openPatient: (patient: Patient, therapistId: string) => Promise<void>
  readonly openSession: (sessionId: string) => Promise<void>
  readonly openLive: (sessionId: string) => void
  readonly startSession: (patient: Patient, therapistId: string) => Promise<void>
  readonly watchBinding: (therapistId: string) => void
  readonly back: () => void
  readonly home: () => void
  /**
   * Drops everything this therapist could see and stops following their phone.
   *
   * Called on sign-out. Zustand stores outlive the sign-in they were filled during, so without
   * this the next clinician at the same console would open it onto the previous one's caseload
   * — and the binding listener would keep running against a therapist document their
   * credentials no longer read.
   */
  readonly reset: () => void
}

export type AddPatientOutcome =
  /**
   * `warning` is not a failure. The patient was created; something secondary to it was not, and
   * the clinician needs to know which so they do not add the same person again looking for it.
   */
  | { readonly ok: true; readonly patient: Patient; readonly warning: string | null }
  | { readonly ok: false; readonly message: string }

let bindingSubscription: (() => void) | null = null
let boundSessionSubscription: (() => void) | null = null

export const useClinicStore = create<ClinicState>((set, get) => ({
  view: { name: 'patients' },
  patients: [],
  selectedPatient: null,
  sessions: [],
  report: null,
  isLoading: false,
  error: null,
  activeSessionId: '',
  activeSessionPatientId: '',
  activeStage: 'explain',

  loadPatients: async (therapistId) => {
    set({ isLoading: true, error: null })
    try {
      const patients = await deps().patients.listForTherapist(therapistId)
      set({ patients })
    } catch (error) {
      set({ error: describe(error) })
    } finally {
      set({ isLoading: false })
    }
  },

  /**
   * Prepended, not appended, and not re-fetched.
   *
   * The list is ordered most-recently-updated first, and a patient created a moment ago is by
   * definition the most recently updated — so the correct position is the top, and a round trip
   * to Firestore to be told that would only add a wait to the one moment the clinician is
   * watching for the record to appear.
   */
  addPatient: async (draft, therapistId) => {
    try {
      const { patient, identityProblem } = await deps().patients.create(draft, therapistId)
      set((state) => ({ patients: [patient, ...state.patients] }))
      return {
        ok: true,
        patient,
        warning:
          identityProblem === null
            ? null
            : `${patient.patientCode} was added, but their identity record was not saved: ` +
              `${identityProblem} The clinical record is complete — add the identity from the ` +
              `patient's own page rather than creating them again.`
      }
    } catch (error) {
      // Not `describe`, whose fallback speaks of loading — this is a write, and "could not load
      // data" is the wrong thing to tell someone whose patient was not saved.
      return {
        ok: false,
        message: error instanceof Error ? error.message : 'The patient could not be saved.'
      }
    }
  },

  openPatient: async (patient, therapistId) => {
    set({
      view: { name: 'patient', patientId: patient.id },
      selectedPatient: patient,
      sessions: [],
      isLoading: true,
      error: null
    })
    try {
      const sessions = await deps().sessions.listForPatient(patient.id, therapistId)
      set({ sessions })
    } catch (error) {
      set({ error: describe(error) })
    } finally {
      set({ isLoading: false })
    }
  },

  openSession: async (sessionId) => {
    set({ view: { name: 'session', sessionId }, report: null, isLoading: true, error: null })
    try {
      const report = await deps().sessions.loadReport(sessionId)
      set({ report })
    } catch (error) {
      set({ error: describe(error) })
    } finally {
      set({ isLoading: false })
    }
  },

  openLive: (sessionId) => set({ view: { name: 'live', sessionId }, error: null }),

  /**
   * Follows `activeSessionId` and resolves which patient it belongs to.
   *
   * The owning patient cannot be read from the session history list: a session that has been
   * created but not started has no `startedAt`, so it is absent from that ordered query. It has
   * to come from the session document itself.
   */
  watchBinding: (therapistId) => {
    bindingSubscription?.()
    bindingSubscription = deps().sessions.observeActiveSession(therapistId, (sessionId) => {
      boundSessionSubscription?.()
      boundSessionSubscription = null

      if (sessionId === null) {
        set({ activeSessionId: '', activeSessionPatientId: '', activeStage: 'explain' })
        return
      }

      set({ activeSessionId: sessionId })
      boundSessionSubscription = deps().sessions.observe(sessionId, (session) =>
        set({
          activeSessionPatientId: session?.patientId ?? '',
          activeStage: stageOf({
            status: session?.status ?? null,
            hasBaseline: session?.baseline != null,
            hasSummary: session?.summary != null
          })
        })
      )
    })
  },

  /**
   * Creates a session for this patient and points the phone at it.
   *
   * Two writes, deliberately in this order: the session document must exist before anything
   * binds to it, or the phone would read `activeSessionId`, find no such session, and refuse to
   * bind — leaving a therapist looking at a live view that can never fill.
   */
  startSession: async (patient, therapistId) => {
    set({ isLoading: true, error: null })
    try {
      /*
       * The watch has to be idle before it can be given to another patient.
       *
       * There is one watch and it runs one state machine, which knows nothing about session ids
       * — "calibrating", "running", "paused" is its entire vocabulary. Moving the phone by
       * repointing `activeSessionId` therefore rebinds the *records* while leaving the watch
       * exactly as it was, still mid-session for the previous patient. The next CALIBRATE tears
       * that session down, and because the phone is by then bound to the new session, the watch's
       * STOPPED phase is written onto the new session's document: a session that reports itself
       * finished before it began.
       *
       * So the previous session is stopped properly and waited for, rather than abandoned.
       */
      const previousSessionId = get().activeSessionId
      if (previousSessionId !== '' && isLocked(get().activeStage)) {
        const released = await releaseWatch(previousSessionId, therapistId, () => get().activeStage)
        if (!released) {
          set({
            error:
              'The session already running did not stop, so the watch is still recording the ' +
              'previous patient. Nothing was created. Open that session and stop it before ' +
              'starting a new one.'
          })
          return
        }
      }

      const sessionId = await deps().sessions.create(patient.id, therapistId)

      /*
       * The ownership mirror: RTDB rules authorise against it, so a session the index has never
       * heard of cannot be driven.
       *
       * Not awaited, and not raced against a stopwatch. A Realtime Database write that cannot
       * reach the server does not fail — it waits — so blocking on it would wedge session
       * creation on a transport problem. But timing it out and reporting the timeout as a
       * failure was worse: a cold RTDB connection routinely takes longer than a few seconds to
       * open, and the warning that produced outlived the write it was complaining about. It sat
       * on screen accusing the database of being unreachable while the phone was already
       * calibrating on a command that same database had just delivered.
       *
       * So the write is watched instead of waited for, and the warning corrects itself.
       */
      watchRegistration(deps().sessionIndex.register(sessionId, therapistId, patient.id), set, get)

      await deps().sessions.setActiveSession(therapistId, sessionId)
      set({
        activeSessionId: sessionId,
        activeSessionPatientId: patient.id,
        view: { name: 'live', sessionId },
        selectedPatient: patient
      })
    } catch (error) {
      set({ error: describe(error) })
    } finally {
      set({ isLoading: false })
    }
  },

  back: () => {
    const { view, selectedPatient } = get()
    if ((view.name === 'session' || view.name === 'live') && selectedPatient !== null) {
      set({ view: { name: 'patient', patientId: selectedPatient.id }, report: null })
    } else {
      set({ view: { name: 'patients' }, selectedPatient: null, sessions: [], report: null })
    }
  },

  /**
   * Straight to the caseload from anywhere. Leaving a live view does not stop the session —
   * the phone keeps recording, and the running-session button in the header leads back.
   */
  home: () =>
    set({ view: { name: 'patients' }, selectedPatient: null, sessions: [], report: null }),

  reset: () => {
    bindingSubscription?.()
    boundSessionSubscription?.()
    bindingSubscription = null
    boundSessionSubscription = null
    set({
      view: { name: 'patients' },
      patients: [],
      selectedPatient: null,
      sessions: [],
      report: null,
      isLoading: false,
      error: null,
      activeSessionId: '',
      activeSessionPatientId: '',
      activeStage: 'explain'
    })
  }
}))

/**
 * A missing composite index is the failure most likely to show up here, and Firestore reports
 * it with a console link rather than anything a user could act on. Surfacing the raw message is
 * deliberate during development — it is the one error where the text is genuinely the fix.
 */
/**
 * Stops whatever the watch is running, and waits for it to actually stop.
 *
 * The wait is the point. STOP is a command, not a function call: it is written to the Realtime
 * Database, consumed by the phone, forwarded to the watch, and only then does the watch leave
 * its session. Returning as soon as the write lands would hand the watch to the next patient
 * while it was still winding down the last one — the exact race this exists to close.
 *
 * What is waited on is the session's own phase rather than the command's status. A completed
 * command means the phone accepted the instruction; only the phase says the watch acted on it,
 * and the phase is what the next calibration collides with.
 */
async function releaseWatch(
  sessionId: string,
  therapistId: string,
  stageNow: () => Stage
): Promise<boolean> {
  try {
    await deps().phoneCommands.issue(sessionId, 'STOP', therapistId)
  } catch {
    return false
  }
  return waitUntil(() => !isLocked(stageNow()), 20000)
}

/**
 * Polls a condition fed by a Firestore listener.
 *
 * Polling rather than subscribing because the subscription already exists — `watchBinding`
 * keeps `activeStage` current — and what is needed here is a way to wait for it to change, not
 * a second listener on the same document racing the first.
 */
async function waitUntil(condition: () => boolean, timeoutMs: number): Promise<boolean> {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    if (condition()) return true
    await new Promise((resolve) => setTimeout(resolve, 250))
  }
  return condition()
}

/**
 * How long the ownership-mirror write may take before it is worth mentioning.
 *
 * Generous because the first Realtime Database operation of a session opens a websocket and
 * exchanges an auth token before it writes anything, and on a cold start that is seconds of
 * perfectly healthy connection setup. Warning sooner does not detect a problem earlier — it
 * just reports the connection being established as though it had failed.
 */
const REGISTRATION_SLOW_MS = 15000

const REGISTRATION_WARNING =
  'The console has not been able to write this session to the Realtime Database. Commands may ' +
  'be refused until the phone binds and writes it instead.'

/**
 * Follows the ownership-mirror write and keeps the warning honest about it.
 *
 * The warning is raised only when the write genuinely fails or genuinely stalls, and is taken
 * back down the moment it lands. That second half is the part that was missing: a slow write
 * that later succeeded left a permanent notice claiming the database was unreachable, which is
 * a worse failure than saying nothing — it directs a clinician at the transport when the
 * transport is fine, and it makes the one banner that would matter easy to ignore.
 */
function watchRegistration(
  registration: Promise<unknown>,
  set: (partial: Partial<ClinicState>) => void,
  get: () => ClinicState
): void {
  let settled = false

  const warn = (): void => {
    if (!settled) set({ error: REGISTRATION_WARNING })
  }
  const withdraw = (): void => {
    if (get().error === REGISTRATION_WARNING) set({ error: null })
  }

  const timer = setTimeout(warn, REGISTRATION_SLOW_MS)

  registration.then(
    () => {
      settled = true
      clearTimeout(timer)
      withdraw()
    },
    () => {
      settled = true
      clearTimeout(timer)
      set({ error: REGISTRATION_WARNING })
    }
  )
}

function describe(error: unknown): string {
  return error instanceof Error ? error.message : 'Could not load data.'
}
