export interface ExtensionConfig {
  apiBaseUrl: string;
  token: string;
}

export interface ContextPayload {
  clientContextId: string;
  pageTitle: string;
  pageUrl: string;
  videoTitle: string | null;
  playbackPositionMs: number | null;
  capturedAt: string;
}

export interface WebContextView {
  id: string;
  pageTitle: string;
  pageUrl: string;
  pageOrigin: string;
  videoTitle: string | null;
  playbackPositionMs: number | null;
  capturedAt: string | null;
  recordingId: string | null;
  recordingTitle: string | null;
  favorite: boolean;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface WebContextPage {
  items: WebContextView[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface ApiOutcome<T> {
  ok: boolean;
  statusCode: number | null;
  data: T | null;
  error: { code: string; message: string } | null;
}

export interface StorageLike {
  get(keys: string[]): Promise<Record<string, unknown>>;
  set(items: Record<string, unknown>): Promise<void>;
}

export interface PageVideoInfo {
  videoAvailable: boolean;
  videoTitle: string | null;
  playbackPositionMs: number | null;
}

export interface ActiveTabInfo {
  title: string;
  url: string;
}
