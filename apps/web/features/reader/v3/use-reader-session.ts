'use client';

import {
  createReaderSessionState,
  readerSessionReducer,
  type OperationToken,
  type ReaderAdapter,
  type ReaderAdapterEvent,
  type ReaderCommand,
  type ReaderLocation,
  type ReaderPositionReport,
  type ReaderOperationKind,
  type ReaderPreferences,
  type ReaderSource
} from '@shuku/reader-core';
import { useCallback, useEffect, useMemo, useReducer, useRef } from 'react';
import { emitReaderDebug } from '../../../lib/reader';
import { ReaderResourceError } from '../api/client';

type ReaderSessionOptions = {
  adapter: ReaderAdapter | null;
  source: ReaderSource;
  initialLocation: ReaderLocation | null;
  initialPosition: ReaderPositionReport | null;
  preferences: ReaderPreferences;
  manualPreferences?: ReaderPreferences;
  onLocationChange: (location: ReaderLocation, percent: number, position?: ReaderPositionReport) => void;
  onPreferencesRejected: (restored: ReaderPreferences) => void;
  onExternalLink?: (href: string) => void;
  onPasswordRequired?: (reason: 'need-password' | 'incorrect-password') => void;
};

function newSessionId() {
  if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) return crypto.randomUUID();
  return `reader-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

function readerOpenError(reason: unknown) {
  if (reason instanceof ReaderResourceError) {
    return {
      code: reason.code, message: reason.code, recoverable: true,
      safeContext: { stage: reason.stage, source: reason.source, status: String(reason.status) },
      cause: reason,
    };
  }
  if (reason instanceof Error) {
    const code = 'code' in reason && typeof reason.code === 'string'
      ? reason.code
      : /^[A-Z][A-Z0-9_]+$/.test(reason.message)
        ? reason.message
        : 'READER_ENGINE_ERROR';
    return { code, message: '阅读引擎失败，未提供详细原因。', recoverable: code !== 'NOVEL_DRM_PROTECTED', cause: reason };
  }
  return { code: 'READER_ENGINE_ERROR', message: '阅读引擎失败，未提供详细原因。', recoverable: true, cause: reason };
}

/**
 * Serializes engine intents without allocating their operation token early.
 * Reset invalidates work that has not started when an adapter session closes.
 */
class SerializedReaderIntentQueue {
  private generation = 0;
  private tail: Promise<void> = Promise.resolve();

  enqueue(run: () => Promise<boolean>) {
    const generation = this.generation;
    const result = this.tail
      .catch(() => undefined)
      .then(async () => {
        if (generation !== this.generation) return false;
        const accepted = await run();
        return generation === this.generation ? accepted : false;
      });
    this.tail = result.then(() => undefined, () => undefined);
    return result;
  }

  reset() {
    this.generation += 1;
    this.tail = Promise.resolve();
  }
}

export class ReaderNavigationIntentQueue extends SerializedReaderIntentQueue {}

/**
 * Readium preference submissions are not cancellable. Keep one active request
 * and coalesce pending slider/toggle changes to the latest requested snapshot.
 */
export class ReaderPreferenceIntentQueue {
  private generation = 0;
  private running = false;
  private pending: {
    generation: number;
    run: () => Promise<boolean>;
    resolve: (accepted: boolean) => void;
    reject: (reason: unknown) => void;
  } | null = null;

  enqueue(run: () => Promise<boolean>) {
    const generation = this.generation;
    return new Promise<boolean>((resolve, reject) => {
      this.pending?.resolve(false);
      this.pending = { generation, run, resolve, reject };
      void this.drain();
    });
  }

  reset() {
    this.generation += 1;
    this.pending?.resolve(false);
    this.pending = null;
  }

  private async drain() {
    if (this.running) return;
    this.running = true;
    try {
      while (this.pending) {
        const current = this.pending;
        this.pending = null;
        if (current.generation !== this.generation) {
          current.resolve(false);
          continue;
        }
        try {
          const accepted = await current.run();
          current.resolve(
            current.generation === this.generation ? accepted : false
          );
        } catch (reason) {
          current.reject(reason);
        }
      }
    } finally {
      this.running = false;
    }
  }
}

/**
 * React owns one session; the adapter owns one rendering engine.
 *
 *   UI command -> operation token -> adapter -> tagged event -> reducer
 *                         |                         |
 *                         +-- AbortController -----+
 *
 * Side effects validate the same token before persisting progress, so stale
 * adapter callbacks cannot bypass the reducer's admission gate.
 */
export function useReaderSession({
  adapter,
  source,
  initialLocation,
  initialPosition,
  preferences,
  manualPreferences = preferences,
  onLocationChange,
  onPreferencesRejected,
  onExternalLink,
  onPasswordRequired
}: ReaderSessionOptions) {
  const sessionIdRef = useRef(newSessionId());
  const initialPreferencesRef = useRef(preferences);
  const [state, dispatch] = useReducer(
    readerSessionReducer,
    undefined,
    () => createReaderSessionState(sessionIdRef.current, initialPreferencesRef.current, source.kind)
  );
  const operationSequencesRef = useRef<Record<ReaderOperationKind, number>>({
    bootstrap: 0,
    navigation: 0,
    render: 0,
    preferences: 0,
    pagination: 0
  });
  const controllersRef = useRef(new Map<ReaderOperationKind, AbortController>());
  const activeControllersRef = useRef(new Set<AbortController>());
  const navigationQueueRef = useRef(new ReaderNavigationIntentQueue());
  const preferenceQueueRef = useRef(new ReaderPreferenceIntentQueue());
  const openedAdapterRef = useRef<ReaderAdapter | null>(null);
  const appliedManualRef = useRef(manualPreferences);
  const appliedPreferencesRef = useRef<ReaderPreferences>(initialPreferencesRef.current);
  const callbacksRef = useRef({ onLocationChange, onPreferencesRejected, onExternalLink, onPasswordRequired });

  useEffect(() => {
    callbacksRef.current = { onLocationChange, onPreferencesRejected, onExternalLink, onPasswordRequired };
  }, [onExternalLink, onLocationChange, onPasswordRequired, onPreferencesRejected]);

  const beginOperation = useCallback((kind: ReaderOperationKind) => {
    // Navigation and preferences are serialized by their intent queues. Other
    // operation classes are latest-wins and cancel their prior work.
    if (kind !== 'navigation' && kind !== 'preferences') {
      controllersRef.current.get(kind)?.abort();
    }
    const controller = new AbortController();
    controllersRef.current.set(kind, controller);
    activeControllersRef.current.add(controller);
    const operation: OperationToken = {
      sessionId: sessionIdRef.current,
      kind,
      sequence: operationSequencesRef.current[kind] + 1
    };
    operationSequencesRef.current[kind] = operation.sequence;
    dispatch({ type: 'operation/begin', operation });
    emitReaderDebug('info', '阅读器操作开始', operation);
    return { operation, signal: controller.signal, controller };
  }, []);

  const finishOperation = useCallback((kind: ReaderOperationKind, controller: AbortController) => {
    activeControllersRef.current.delete(controller);
    if (controllersRef.current.get(kind) === controller) controllersRef.current.delete(kind);
  }, []);

  const isAcceptedEvent = useCallback((event: ReaderAdapterEvent) => {
    return event.sessionId === sessionIdRef.current
      && event.operation.sequence === operationSequencesRef.current[event.operation.kind];
  }, []);

  useEffect(() => {
    if (!adapter || openedAdapterRef.current === adapter) return undefined;
    const navigationQueue = navigationQueueRef.current;
    const preferenceQueue = preferenceQueueRef.current;
    const activeControllers = activeControllersRef.current;
    const controllers = controllersRef.current;
    openedAdapterRef.current = adapter;
    const { operation, signal, controller } = beginOperation('bootstrap');
    let adapterReady = false;
    const unsubscribe = adapter.subscribe((event) => {
      if (!isAcceptedEvent(event)) {
        emitReaderDebug('warning', '已丢弃过期阅读器事件', {
          type: event.type,
          operation: event.operation,
          activeSessionId: sessionIdRef.current
        });
        return;
      }
      dispatch({ type: 'adapter/event', event });
      if (event.type === 'ready') adapterReady = true;
      // Preference-driven reflow may report a visually different EPUB page.
      // Initial restore and preference reflow may update the in-memory session,
      // but neither is a user navigation and neither may become a mutation.
      if (
        event.type === 'location-changed'
        && event.cause !== 'layout'
        && (event.operation.kind !== 'preferences' || event.cause === 'scroll')
        && (event.operation.kind !== 'bootstrap' || adapterReady)
      ) {
        if (event.position) callbacksRef.current.onLocationChange(event.location, event.percent, event.position);
      } else if (event.type === 'external-link') {
        callbacksRef.current.onExternalLink?.(event.href);
      } else if (event.type === 'password-required') {
        callbacksRef.current.onPasswordRequired?.(event.reason);
      }
    });

    void adapter.open({
      sessionId: sessionIdRef.current,
      operation,
      signal,
      source,
      initialLocation,
      initialPosition,
      preferences: initialPreferencesRef.current
    }).catch((reason) => {
      if (signal.aborted) return;
      dispatch({
        type: 'session/fail',
        operation,
        error: readerOpenError(reason)
      });
    }).finally(() => finishOperation('bootstrap', controller));

    return () => {
      unsubscribe();
      navigationQueue.reset();
      preferenceQueue.reset();
      activeControllers.forEach((controller) => controller.abort());
      activeControllers.clear();
      controllers.clear();
      openedAdapterRef.current = null;
      void adapter.dispose();
      dispatch({ type: 'session/dispose' });
    };
  }, [adapter, beginOperation, finishOperation, initialLocation, initialPosition, isAcceptedEvent, source]);

  useEffect(() => {
    if (!adapter || openedAdapterRef.current !== adapter || appliedPreferencesRef.current === preferences) return;
    const requestedPreferences = preferences;
    const apply = async () => {
      if (!adapter || openedAdapterRef.current !== adapter) return false;
      const context = beginOperation('preferences');
      dispatch({
        type: 'preferences/replace',
        operation: context.operation,
        preferences: requestedPreferences
      });
      const restoreAppliedPreferences = (reason: unknown) => {
        const restored = appliedPreferencesRef.current;
        dispatch({ type: 'preferences/replace', operation: context.operation, preferences: restored });
        callbacksRef.current.onPreferencesRejected(appliedManualRef.current);
        emitReaderDebug('warning', '阅读设置应用失败', {
          operation: context.operation,
          reason: reason instanceof Error ? reason.message : String(reason),
          contentPreserved: true
        });
      };
      try {
        const acknowledgement = await adapter.applyPreferences(
          requestedPreferences,
          { ...context, manualPreferences }
        );
        if (context.signal.aborted) return false;
        dispatch({ type: 'operation/complete', operation: context.operation });
        if (acknowledgement.accepted) {
          appliedPreferencesRef.current = requestedPreferences;
          appliedManualRef.current = manualPreferences;
        } else {
          restoreAppliedPreferences(acknowledgement.reason);
        }
        return acknowledgement.accepted;
      } catch (reason) {
        if (context.signal.aborted) return false;
        dispatch({ type: 'operation/complete', operation: context.operation });
        restoreAppliedPreferences(reason);
        return false;
      } finally {
        finishOperation('preferences', context.controller);
      }
    };
    // Readium can drop the chapter activation callback if CSS is submitted
    // while it is hiding a frame. Keep slider coalescing, but serialize the
    // actual submission with page turns, including incoming synced settings.
    // PDF also reads the target page while rendering a new layout or zoom.
    const navigation = navigationQueueRef.current;
    void preferenceQueueRef.current.enqueue(source.kind === 'reflowable' || source.kind === 'pdf' ? () => navigation.enqueue(apply) : apply);
  }, [adapter, beginOperation, finishOperation, preferences, manualPreferences, source.kind]);

  const executeNow = useCallback(async (command: ReaderCommand, kind: 'navigation' | 'render') => {
    if (!adapter || openedAdapterRef.current !== adapter) return false;
    const context = beginOperation(kind);
    try {
      const acknowledgement = await adapter.execute(command, context);
      if (context.signal.aborted) return false;
      dispatch({ type: 'operation/complete', operation: context.operation });
      return acknowledgement.accepted;
    } catch (reason) {
      if (context.signal.aborted) return false;
      if (command.type === 'go-to-position' && reason instanceof Error && reason.message === 'LOCATION_RESTORE_FAILED') {
        dispatch({ type: 'operation/complete', operation: context.operation });
        return false;
      }
      dispatch({
        type: 'session/fail',
        operation: context.operation,
        error: {
          code: reason instanceof Error && /^[A-Z][A-Z0-9_]+$/.test(reason.message)
            ? reason.message
            : 'READER_COMMAND_FAILED',
          message: reason instanceof Error ? reason.message : '阅读操作失败',
          recoverable: true
        }
      });
      return false;
    } finally {
      finishOperation(context.operation.kind, context.controller);
    }
  }, [adapter, beginOperation, finishOperation]);

  const navigate = useCallback((run: (execute: (command: ReaderCommand) => Promise<boolean>) => Promise<boolean>) =>
    navigationQueueRef.current.enqueue(() => run((command) => executeNow(command, 'navigation'))), [executeNow]);

  const execute = useCallback((command: ReaderCommand) => {
    if (command.type === 'retry') return executeNow(command, 'render');
    return navigationQueueRef.current.enqueue(() => executeNow(command, 'navigation'));
  }, [executeNow]);

  const controls = useMemo(() => ({
    next: () => execute({ type: 'next' }),
    prev: () => execute({ type: 'previous' }),
    first: () => execute({ type: 'first' }),
    last: () => execute({ type: 'last' }),
    jumpToProgress: (percent: number) => execute({ type: 'go-to-progress', progression: Math.max(0, Math.min(1, percent / 100)) }),
    jumpToHref: (href: string) => execute({ type: 'go-to-href', href }),
    jumpToIndex: (index: number) => execute({ type: 'go-to-index', index }),
    retry: () => execute({ type: 'retry' })
  }), [execute]);

  return { state, controls, execute, navigate };
}
