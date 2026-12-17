import { useEffect, useRef, useState } from 'react';
import { mobileLoginApi as api, MobileLoginError, type Invitation, type PairState } from './api';

type Active = {
  controller: AbortController;
  invite: Invitation;
  submitted: boolean;
  poll: () => Promise<void>;
};

export function usePairing() {
  const active = useRef<Active | null>(null);
  const [invite, setInvite] = useState<Invitation>();
  const [progress, setProgress] = useState<PairState>({ state: 'waiting', applications: [] });
  const [problem, setProblem] = useState<'start' | 'poll' | 'decide'>();
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    let timer: ReturnType<typeof setTimeout>;
    let revision = 0;
    let ended = false;
    let invitation: Invitation | undefined;

    async function start() {
      if (signal.aborted) return;
      try {
        // A late start response still carries the ID needed to revoke the invitation.
        const current = await api.start();
        if (signal.aborted) {
          await api.cancel(current.invitationId);
          return;
        }
        invitation = current;
        setInvite(current);
        const session: Active = {
          invite: current, controller, submitted: false,
          async poll() {
            clearTimeout(timer);
            const request = ++revision;
            try {
              const status = await api.status(current.invitationId, signal);
              if (signal.aborted || revision !== request || session.submitted) return;
              setProblem(previous => previous === 'poll' ? undefined : previous);
              setProgress(status);
              ended = status.state !== 'waiting' && status.state !== 'approved';
            } catch (error) {
              if (signal.aborted || revision !== request || session.submitted) return;
              if (error instanceof MobileLoginError && error.message === 'PAIR_INVALID') {
                ended = true;
                setProgress({ state: 'expired', applications: [] });
              } else {
                setProblem('poll');
              }
            }
            if (!ended && !signal.aborted) timer = setTimeout(() => void session.poll(), current.pollIntervalMs);
          }
        };
        active.current = session;
        await session.poll();
      } catch {
        if (!signal.aborted) setProblem('start');
      }
    }
    // Avoid creating an invitation for an abandoned render.
    void Promise.resolve().then(start);
    return () => {
      controller.abort();
      clearTimeout(timer);
      active.current = null;
      if (invitation && !ended) {
        void api.cancel(invitation.invitationId).catch(() => {
          // The owner can no longer interact with this dialog. The server also expires the invitation.
        });
      }
    };
  }, []);

  async function decide(applicationId: string, approve: boolean) {
    const session = active.current;
    if (!session || session.submitted) return;
    session.submitted = true;
    setBusy(true);
    setProblem(undefined);
    const { signal } = session.controller;
    try {
      await api.decide(session.invite.invitationId, applicationId, approve, signal);
      if (signal.aborted) return;
      setProgress(current => approve
        ? { state: 'approved', applications: [] }
        : { state: 'waiting', applications: current.applications.filter(item => item.applicationId !== applicationId) });
    } catch {
      if (!signal.aborted) setProblem('decide');
    } finally {
      session.submitted = false;
      if (!signal.aborted) {
        setBusy(false);
        await session.poll();
      }
    }
  }

  return { invite, progress, problem, busy, decide };
}
