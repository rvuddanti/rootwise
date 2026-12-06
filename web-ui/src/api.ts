import type { FeedItem, Incident, IncidentView, Me, Proposal, Report, ReportResult } from "./types";

export class Unauthorized extends Error {}

async function request(method: string, path: string, body?: unknown): Promise<Response> {
  const res = await fetch(path, {
    method,
    credentials: "same-origin",
    headers: body !== undefined ? { "Content-Type": "application/json" } : undefined,
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  if (res.status === 401) throw new Unauthorized();
  if (!res.ok) {
    const detail = await res.json().catch(() => ({}));
    throw new Error(detail.error ?? `${res.status} ${res.statusText}`);
  }
  return res;
}

async function call<T>(method: string, path: string, body?: unknown): Promise<T> {
  const res = await request(method, path, body);
  return res.status === 204 ? (undefined as T) : res.json();
}

async function report(days: number, refresh: boolean): Promise<ReportResult> {
  const res = await request("GET", `/api/reports/summary?days=${days}${refresh ? "&refresh=true" : ""}`);
  return { report: (await res.json()) as Report, cache: res.headers.get("X-Cache") ?? "?" };
}

export const api = {
  login: (username: string, password: string) => call<Me>("POST", "/api/auth/login", { username, password }),
  me: () => call<Me>("GET", "/api/auth/me"),
  logout: () => call<void>("POST", "/api/auth/logout"),
  incidents: () => call<Incident[]>("GET", "/api/incidents"),
  incident: (id: string) => call<IncidentView>("GET", `/api/incidents/${id}`),
  approve: (id: string, proposalId: string) =>
    call<Proposal>("POST", `/api/incidents/${id}/proposals/${proposalId}/approve`),
  reject: (id: string, proposalId: string, reason: string) =>
    call<Proposal>("POST", `/api/incidents/${id}/proposals/${proposalId}/reject`, { reason }),
  report,
  csvUrl: (days: number) => `/api/reports/incidents.csv?days=${days}`,
  sendDigest: () => call<{ eventId?: string; status: string }>("POST", "/api/reports/digest"),
  notifications: (limit = 30) => call<{ items: FeedItem[] }>("GET", `/api/notifications?limit=${limit}`),
};

/** Subscribes to server-sent "incident changed" signals; EventSource reconnects on its own. */
export function subscribe(path: string, onChange: (incidentId: string) => void): () => void {
  const source = new EventSource(path, { withCredentials: true });
  source.addEventListener("incident", (e) => {
    try {
      onChange(JSON.parse((e as MessageEvent).data).id);
    } catch {
      /* ignore malformed frames */
    }
  });
  return () => source.close();
}
