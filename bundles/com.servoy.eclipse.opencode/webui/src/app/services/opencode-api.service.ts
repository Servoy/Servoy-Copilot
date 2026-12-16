import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { EMPTY, Observable, catchError, expand, map, of, reduce } from 'rxjs';

import {
  CommandInfo,
  FormAnswer,
  FormInfo,
  MessageWithParts,
  PermissionDecision,
  PermissionRequest,
  SendPart,
  Session,
  WorkspaceFile
} from '../models/opencode.models';
import { mapV2Message } from './v2-mapping';

/**
 * One page of a session's messages: the chronological {@link MessageWithParts}
 * for the page, plus {@code olderCursor} - the opaque cursor that fetches the
 * page of still-OLDER messages before these, or {@code null} when this is the
 * start of the conversation. opencode returns messages newest-first (desc) with
 * a {@code cursor.next} that pages toward older history; this wrapper maps that
 * page to chronological order and surfaces {@code cursor.next} as
 * {@code olderCursor}.
 */
export interface MessagePage {
  messages: MessageWithParts[];
  olderCursor: string | null;
}

/**
 * Typed wrappers over the BFF servlet's {@code ./rest_api/**} endpoints, which
 * proxy the opencode (V2, {@code @opencode/cli} 2.x) HTTP API under
 * {@code /api/**} (the servlet rewrites {@code rest_api/x} to {@code /api/x} and
 * injects the project directory + basic-auth server-side).
 *
 * V2 wraps every response in an envelope ({@code { data }} or
 * {@code { location, data }}); these wrappers unwrap it so callers keep seeing
 * plain values. All calls are relative to the Angular base href
 * ({@code /servoy_ai/}) so the app is location-independent.
 */
@Injectable({ providedIn: 'root' })
export class OpencodeApiService {
  private readonly http = inject(HttpClient);

  /** Base for all API calls, relative to the app base href. */
  private readonly base = 'rest_api';

  /** List root + subagent sessions (V2 {@code GET /session} -> {@code { data }}). */
  listSessions(): Observable<Session[]> {
    return this.http
      .get<{ data?: Session[] }>(`${this.base}/session`)
      .pipe(map((r) => r?.data ?? []));
  }

  listCommands(): Observable<CommandInfo[]> {
    return this.http.get<unknown>(`${this.base}/command`).pipe(
      map((r) => {
        const list = Array.isArray(r) ? r : (r as { data?: unknown } | null)?.data;
        if (!Array.isArray(list)) {
          return [];
        }
        return list.filter(
          (c): c is CommandInfo => !!c && typeof (c as { name?: unknown }).name === 'string'
        );
      })
    );
  }

  /**
   * Ids of the sessions with a running execution (V2 {@code GET /session/active}
   * -> {@code { data: { [id]: { type } } }}). Any failure yields an empty set.
   */
  getActiveSessions(): Observable<ReadonlySet<string>> {
    return this.http.get<{ data?: Record<string, unknown> }>(`${this.base}/session/active`).pipe(
      map((r) => new Set(Object.keys(r?.data ?? {})) as ReadonlySet<string>),
      catchError(() => of(new Set<string>() as ReadonlySet<string>))
    );
  }

  /** Create a session (V2 {@code POST /session} -> {@code { data }}). */
  createSession(title?: string): Observable<Session> {
    return this.http
      .post<{ data: Session }>(`${this.base}/session`, title ? { title } : {})
      .pipe(map((r) => r.data));
  }

  /** Fetch one session (V2 {@code GET /session/:id} -> {@code { data }}). */
  getSession(id: string): Observable<Session> {
    return this.http
      .get<{ data: Session }>(`${this.base}/session/${encodeURIComponent(id)}`)
      .pipe(map((r) => r.data));
  }

  /**
   * Rename a session (V2 {@code PATCH /session/:id}, body {@code { title }}).
   * V2 returns 204 No Content, so this resolves to {@code void}.
   */
  updateSessionTitle(id: string, title: string): Observable<void> {
    return this.http.patch<void>(`${this.base}/session/${encodeURIComponent(id)}`, { title });
  }

  // NOTE: the UI deliberately does not archive sessions. opencode 2.1.x DID add
  // archiving back - PATCH /session/:id now honours an `archived` boolean (there
  // are session.archive/unarchive operations, a `session.archived` bus event and
  // a `time.archived` stamp) - but we do not surface it: the Archive action was
  // removed from the UI and delete is the only removal. (The startup-session
  // picker still skips any session that carries `time.archived`, so a session
  // archived by another client stays hidden.) Re-add archiving here if the UI
  // ever wants it again.

  /** Permanently delete a session (V2 {@code DELETE /session/:id}, 204). */
  deleteSession(id: string): Observable<void> {
    return this.http.delete<void>(`${this.base}/session/${encodeURIComponent(id)}`);
  }

  /**
   * Fetch ONE page of a session's messages (V2
   * {@code GET /session/:id/message} -> {@code { data, cursor }}), newest page
   * first. Pass {@code olderCursor} from a previous {@link MessagePage} to fetch
   * the page of OLDER messages before it. Each raw V2 message is normalised to
   * {@link MessageWithParts}; opencode returns the page newest-first (desc), so
   * it is reversed to chronological order. The returned {@code olderCursor} is
   * opencode's {@code cursor.next} (which pages toward older history), or
   * {@code null} at the start of the conversation.
   */
  listMessagePage(id: string, options?: { limit?: number; cursor?: string }): Observable<MessagePage> {
    let params = new HttpParams();
    if (options?.limit != null) {
      params = params.set('limit', String(options.limit));
    }
    if (options?.cursor) {
      // The cursor already encodes the order; `cursor` and `order` are mutually
      // exclusive on the server, so never send `order` alongside it.
      params = params.set('cursor', options.cursor);
    }
    return this.http
      .get<{ data?: unknown[]; cursor?: { next?: string | null } }>(
        `${this.base}/session/${encodeURIComponent(id)}/message`,
        { params }
      )
      .pipe(
        map((r) => ({
          messages: (r?.data ?? []).map(mapV2Message).reverse(),
          olderCursor: r?.cursor?.next ?? null
        }))
      );
  }

  /**
   * Convenience: the newest page only, as a plain chronological list. Kept for
   * callers that do not paginate.
   */
  listMessages(id: string, limit?: number): Observable<MessageWithParts[]> {
    return this.listMessagePage(id, { limit }).pipe(map((page) => page.messages));
  }

  /**
   * Fetch the WHOLE session, following the older-cursor until the start of the
   * conversation, and return every message in chronological order. Used by
   * export so the file is the complete session, not just the newest page.
   */
  listAllMessages(id: string): Observable<MessageWithParts[]> {
    return this.listMessagePage(id).pipe(
      // Keep paging toward older history until there is no older cursor left.
      expand((page) => (page.olderCursor ? this.listMessagePage(id, { cursor: page.olderCursor }) : EMPTY)),
      // Each page is a chronological block; older pages arrive later, so
      // prepend them to build the full chronological history.
      reduce((all, page) => [...page.messages, ...all], [] as MessageWithParts[])
    );
  }

  /**
   * Send a prompt (V2 {@code POST /session/:id/prompt}, body {@code { text }}).
   * V2 has a single {@code text} field rather than a {@code parts} array; the
   * text parts are concatenated. Streaming continues on {@code /event}.
   * <p>
   * Each attachment is a {@code PromptInput.FileAttachment}:
   * {@code { uri, name? }}. opencode takes the content from {@code uri} (a
   * {@code data:} URL for an inline/pasted image, or a {@code file:} URL / path
   * reference) and detects the mime type itself - there is no {@code mime} or
   * {@code filename} input field. (opencode 2.0.26 renamed the field to
   * {@code uri}; sending the old {@code url}/{@code filename}/{@code mime} shape
   * is rejected with "Missing key ... uri".)
   */
  sendPrompt(id: string, parts: SendPart[]): Observable<void> {
    const text = parts
      .filter((p) => p.type === 'text' && p.text)
      .map((p) => p.text)
      .join('\n');
    const files = parts
      .filter((p) => p.type === 'file' && p.url)
      .map((p) => {
        const file: { uri: string; name?: string } = { uri: p.url as string };
        if (p.filename) {
          file.name = p.filename;
        }
        return file;
      });
    const body: Record<string, unknown> = { text };
    if (files.length > 0) {
      body['files'] = files;
    }
    return this.http.post<void>(
      `${this.base}/session/${encodeURIComponent(id)}/prompt`,
      body
    );
  }

  /**
   * Interrupt the running turn (V2 {@code POST /session/:id/interrupt},
   * replacing V1's {@code /abort}).
   */
  interrupt(id: string): Observable<void> {
    return this.http.post<void>(`${this.base}/session/${encodeURIComponent(id)}/interrupt`, {});
  }

  /**
   * Read a workspace text file through the BFF's own {@code GET file?path=}
   * route (not the opencode proxy; the servlet enforces the workspace
   * boundary). The query is built by hand because {@code HttpParams} leaves
   * {@code +} unescaped.
   */
  readWorkspaceFile(path: string): Observable<WorkspaceFile> {
    return this.http.get<WorkspaceFile>(`file?path=${encodeURIComponent(path)}`);
  }

  /**
   * List a session's pending interactive forms (V2
   * {@code GET /session/:id/form} -> {@code { data }}). Used to recover a form
   * that is still open after a reload, since {@code form.created} may have been
   * missed while the page was gone.
   */
  listPendingForms(sessionID: string): Observable<FormInfo[]> {
    return this.http
      .get<{ data?: FormInfo[] }>(`${this.base}/session/${encodeURIComponent(sessionID)}/form`)
      .pipe(map((r) => r?.data ?? []));
  }

  /**
   * List the pending forms of every session in the location ({@code GET /form}).
   * Never fails: any error maps to an empty list, so callers can fall back to
   * per-session queries.
   */
  listAllPendingForms(): Observable<FormInfo[]> {
    return this.http.get<{ data?: FormInfo[] } | FormInfo[]>(`${this.base}/form`).pipe(
      map((r) => (Array.isArray(r) ? r : (r?.data ?? []))),
      catchError(() => of([] as FormInfo[]))
    );
  }

  /**
   * Answer a pending form (V2 {@code POST /session/:id/form/:formID/reply}, body
   * {@code { answer }}). The answer is keyed by each field's {@code key}. V2
   * returns 204 No Content, so this resolves to {@code void}; answering unblocks
   * the waiting agent turn.
   */
  replyToForm(sessionID: string, formID: string, answer: FormAnswer): Observable<void> {
    return this.http.post<void>(
      `${this.base}/session/${encodeURIComponent(sessionID)}/form/${encodeURIComponent(formID)}/reply`,
      { answer }
    );
  }

  /**
   * Cancel a pending form (V2 {@code DELETE /session/:id/form/:formID}, 204).
   * Cancelling aborts the waiting turn.
   */
  cancelForm(sessionID: string, formID: string): Observable<void> {
    return this.http.delete<void>(
      `${this.base}/session/${encodeURIComponent(sessionID)}/form/${encodeURIComponent(formID)}`
    );
  }

  listPendingPermissions(sessionID: string): Observable<PermissionRequest[]> {
    return this.http
      .get<{ data?: PermissionRequest[] }>(
        `${this.base}/session/${encodeURIComponent(sessionID)}/permission`
      )
      .pipe(map((r) => r?.data ?? []));
  }

  listAllPendingPermissions(): Observable<PermissionRequest[]> {
    return this.http
      .get<{ data?: PermissionRequest[] } | PermissionRequest[]>(`${this.base}/permission/request`)
      .pipe(
        map((r) => (Array.isArray(r) ? r : (r?.data ?? []))),
        catchError(() => of([] as PermissionRequest[]))
      );
  }

  replyPermission(
    sessionID: string,
    requestID: string,
    decision: PermissionDecision,
    message?: string
  ): Observable<void> {
    const body: { decision: PermissionDecision; message?: string } = { decision };
    if (message) {
      body.message = message;
    }
    return this.http.post<void>(
      `${this.base}/session/${encodeURIComponent(sessionID)}/permission/${encodeURIComponent(requestID)}/reply`,
      body
    );
  }
}
