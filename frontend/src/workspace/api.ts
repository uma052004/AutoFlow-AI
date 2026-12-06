export type Membership = { organizationId: string; name: string; role: string };
export type Session = { user: { email: string }; memberships: Membership[] };

export class ApiError extends Error {
  constructor(public readonly status: number, message: string) { super(message); }
}

export async function request(path: string, options?: RequestInit) {
  const response = await fetch('/api/v1' + path, { cache: 'no-store', ...options });
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    const messages: Partial<Record<number, string>> = {
      400: 'Check the information you entered.', 401: 'Your session has ended.',
      403: 'Your workspace role does not allow this action.',
      404: 'This workspace or record is unavailable.',
      409: 'This request conflicts with a recent change. Refresh and try again.',
    };
    throw new ApiError(response.status, problem?.detail ?? messages[response.status] ?? 'The request failed. Please try again.');
  }
  return response;
}

export async function write(path: string, method: 'POST' | 'PATCH' | 'DELETE', body?: URLSearchParams | FormData | object, key?: string) {
  const csrf = await (await request('/auth/csrf')).json();
  const headers: Record<string, string> = { [csrf.headerName]: csrf.token };
  const json = body !== undefined && !(body instanceof URLSearchParams) && !(body instanceof FormData);
  if (json) headers['Content-Type'] = 'application/json';
  if (key) headers['Idempotency-Key'] = key;
  return request(path, { method, headers, body: json ? JSON.stringify(body) : body as URLSearchParams | FormData | undefined });
}

export function orgs(session: Session) {
  return session.memberships.filter((item, index, all) =>
    all.findIndex(member => member.organizationId === item.organizationId) === index);
}

export function label(key: string) {
  return key.toLowerCase().replaceAll('_', ' ').replace(/^./, char => char.toUpperCase());
}

export function dateTime(value: string, timeZone?: string) {
  const options: Intl.DateTimeFormatOptions = { dateStyle: 'medium', timeStyle: 'short' };
  let formatter: Intl.DateTimeFormat;
  try {
    formatter = new Intl.DateTimeFormat(undefined, { ...options, timeZone });
  } catch (error) {
    if (!(error instanceof RangeError) || !timeZone) throw error;
    formatter = new Intl.DateTimeFormat(undefined, options);
  }
  return formatter.format(new Date(value));
}

export const statuses = ['PENDING', 'PROCESSING', 'AWAITING_APPROVAL', 'APPROVED', 'RESOLVED'];
export const categories = ['GENERAL', 'BILLING', 'TECHNICAL_SUPPORT', 'ACCOUNT', 'FEEDBACK'];
export const priorities = ['LOW', 'NORMAL', 'HIGH', 'URGENT'];
export const sources = ['EMAIL', 'WEB', 'PHONE', 'CHAT', 'OTHER'];

export type Summary = {
  id: string; customerName: string; subject: string; source: string; category: string;
  priority: string; status: string; department: string | null; synthetic: boolean;
  createdAt: string; updatedAt: string;
};
export type Detail = {
  enquiry: Summary; customerEmail: string; message: string; version: number;
  allowedStatuses: string[];
  approvalId: string | null;
  activity: { id: string; event: string; previousStatus: string | null; nextStatus: string; occurredAt: string }[];
};
export type Overview = {
  total: number; statuses: Record<string, number>; categories: Record<string, number>;
  activity: { date: string; count: number }[]; recent: Summary[];
};
export type Page = { items: Summary[]; total: number; page: number; size: number };
