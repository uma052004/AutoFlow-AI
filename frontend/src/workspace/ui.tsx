import { createContext, useContext, useEffect, useState } from 'react';
import type { MouseEvent, ReactNode } from 'react';
import { ApiError, dateTime, request } from './api';

export const WorkspaceTimezone = createContext<string | null>(null);

export function useDateTime() {
  const timezone = useContext(WorkspaceTimezone);
  return (value: string) => dateTime(value, timezone ?? undefined);
}

export type Navigate = (path: string, replace?: boolean) => void;
export type Scope = { root: string; api: string; operator: boolean; approver: boolean; navigate: Navigate };

export function Link({ to, navigate, children, className, current }: {
  to: string; navigate: Navigate; children: ReactNode; className?: string; current?: boolean;
}) {
  function follow(event: MouseEvent<HTMLAnchorElement>) {
    if (event.metaKey || event.ctrlKey || event.altKey || event.shiftKey || event.button !== 0) return;
    event.preventDefault();
    navigate(to);
  }
  return <a href={to} className={className} onClick={follow} aria-current={current ? 'page' : undefined}>{children}</a>;
}

export function useLoad<T>(path: string) {
  const [attempt, setAttempt] = useState(0);
  const [result, setResult] = useState<{ path: string; attempt: number; data?: T; error?: string }>();
  useEffect(() => {
    if (!path) return;
    const controller = new AbortController();
    request(path, { signal: controller.signal }).then(response => response.json()).then(data => {
      if (!controller.signal.aborted) setResult({ path, attempt, data });
    }).catch(error => {
      if (controller.signal.aborted) return;
      if (error instanceof ApiError && error.status === 401) {
        window.location.replace('/#signin');
        return;
      }
      setResult({ path, attempt, error: error.message || 'Unable to load this view.' });
    });
    return () => controller.abort();
  }, [path, attempt]);
  const visible = result?.path === path && result.attempt === attempt ? result : undefined;
  return { data: visible?.data, error: visible?.error, retry: () => setAttempt(value => value + 1) };
}

export function Notice({ children, error, retry }: { children: ReactNode; error?: boolean; retry?: () => void }) {
  return <div className="ws-notice" role={error ? 'alert' : 'status'}><p>{children}</p>
    {retry && <button className="ws-button ws-outline" onClick={retry}>Try again</button>}
  </div>;
}
