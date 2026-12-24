import { formatPlaybackPosition, buildContextPayload, newClientContextId } from './collector.js';
import type { ContextPayload, ExtensionConfig, PageVideoInfo, WebContextPage, WebContextView } from './types.js';

interface ResponseLike<T = unknown> {
  ok: boolean;
  code?: string | null;
  message?: string;
  data?: T;
  config?: ExtensionConfig;
}

function byId<T extends HTMLElement>(id: string): T {
  const element = document.getElementById(id);
  if (!element) {
    throw new Error(`缺少界面元素 ${id}`);
  }
  return element as T;
}

const elements = {
  status: byId<HTMLParagraphElement>('connection-status'),
  apiBaseUrl: byId<HTMLInputElement>('api-base-url'),
  token: byId<HTMLInputElement>('pairing-token'),
  saveSettings: byId<HTMLButtonElement>('save-settings'),
  settingsMessage: byId<HTMLParagraphElement>('settings-message'),
  collect: byId<HTMLButtonElement>('collect'),
  send: byId<HTMLButtonElement>('send'),
  actionMessage: byId<HTMLParagraphElement>('action-message'),
  preview: byId<HTMLDivElement>('preview'),
  contexts: byId<HTMLDivElement>('contexts'),
  refreshContexts: byId<HTMLButtonElement>('refresh-contexts')
};

let currentPayload: ContextPayload | null = null;

function sendMessage<T = unknown>(message: unknown): Promise<ResponseLike<T>> {
  return new Promise((resolve) => {
    chrome.runtime.sendMessage(message, (response: unknown) => {
      if (chrome.runtimeLastError?.message) {
        resolve({ ok: false, code: 'RUNTIME_ERROR', message: chrome.runtimeLastError.message });
        return;
      }
      resolve((response as ResponseLike<T> | undefined)
        ?? { ok: false, code: 'EMPTY_RESPONSE', message: '扩展后台未返回响应' });
    });
  });
}

function setText(element: HTMLElement, text: string): void {
  element.textContent = text;
}

function queryActiveTab(): Promise<{ id: number; title: string; url: string }> {
  return new Promise((resolve, reject) => {
    chrome.tabs.query({ active: true, currentWindow: true }, (tabs) => {
      const tab = tabs[0];
      if (!tab || typeof tab.id !== 'number') {
        reject(new Error('无法读取当前标签页'));
        return;
      }
      resolve({ id: tab.id, title: tab.title ?? '', url: tab.url ?? '' });
    });
  });
}

function readVideoInPage(): PageVideoInfo {
  const videos = Array.from(document.querySelectorAll('video'));
  if (videos.length === 0) {
    return { videoAvailable: false, videoTitle: null, playbackPositionMs: null };
  }
  const video = videos.find((item) => {
    const candidate = item as HTMLVideoElement;
    return Boolean(candidate.currentSrc || candidate.src || !candidate.paused);
  }) ?? videos[0] as HTMLVideoElement;
  const titleAttr = video.getAttribute('title') ?? video.getAttribute('aria-label')
    ?? video.getAttribute('data-title') ?? '';
  const currentTime = typeof video.currentTime === 'number' && Number.isFinite(video.currentTime)
    ? video.currentTime : NaN;
  return {
    videoAvailable: true,
    videoTitle: titleAttr.trim() || null,
    playbackPositionMs: Number.isFinite(currentTime) && currentTime >= 0
      ? Math.round(currentTime * 1000) : null
  };
}

function readVideoForTab(tabId: number): Promise<PageVideoInfo> {
  return new Promise((resolve) => {
    try {
      chrome.scripting.executeScript({
        target: { tabId },
        func: readVideoInPage
      }, (results) => {
        if (chrome.runtimeLastError?.message || !results?.[0]?.result) {
          resolve({ videoAvailable: false, videoTitle: null, playbackPositionMs: null });
          return;
        }
        resolve(results[0].result);
      });
    } catch {
      resolve({ videoAvailable: false, videoTitle: null, playbackPositionMs: null });
    }
  });
}

async function refreshStatus(): Promise<void> {
  const response = await sendMessage<{ connected: boolean; userId: string; contextCount: number }>({ type: 'GET_STATUS' });
  if (response.ok && response.data) {
    setText(elements.status,
      `已连接桌面端 · 用户 ${response.data.userId} · 已有网页上下文 ${response.data.contextCount} 条`);
    elements.status.className = 'ok';
  } else {
    setText(elements.status, `未连接：${response.message ?? '请检查桌面端与配对令牌'}`);
    elements.status.className = 'err';
  }
}

async function loadSettings(): Promise<void> {
  const response = await sendMessage<never>({ type: 'GET_SETTINGS' });
  if (response.ok && response.config) {
    elements.apiBaseUrl.value = response.config.apiBaseUrl;
    elements.token.value = response.config.token;
  }
}

async function saveSettings(): Promise<void> {
  const response = await sendMessage<never>({
    type: 'SAVE_SETTINGS',
    config: { apiBaseUrl: elements.apiBaseUrl.value.trim(), token: elements.token.value.trim() }
  });
  setText(elements.settingsMessage, response.message ?? (response.ok ? '已保存' : '保存失败'));
  elements.settingsMessage.className = response.ok ? 'ok' : 'err';
  if (response.ok) {
    await refreshStatus();
  }
}

function renderPreview(payload: ContextPayload): void {
  elements.preview.replaceChildren();
  const rows: Array<[string, string]> = [
    ['网页标题', payload.pageTitle],
    ['页面 URL', payload.pageUrl],
    ['视频标题', payload.videoTitle ?? '不可用（页面未提供可读视频信息）'],
    ['视频播放位置', formatPlaybackPosition(payload.playbackPositionMs)],
    ['采集时间', payload.capturedAt],
    ['采集 ID', payload.clientContextId]
  ];
  for (const [label, value] of rows) {
    const row = document.createElement('div');
    row.className = 'row';
    const key = document.createElement('span');
    key.className = 'key';
    key.textContent = label;
    const val = document.createElement('span');
    val.className = 'value';
    val.textContent = value;
    row.append(key, val);
    elements.preview.append(row);
  }
}

async function collectCurrentPage(): Promise<void> {
  elements.collect.disabled = true;
  setText(elements.actionMessage, '正在读取当前网页信息…');
  elements.actionMessage.className = '';
  try {
    const tab = await queryActiveTab();
    const video = await readVideoForTab(tab.id);
    const payload = buildContextPayload(
      { title: tab.title, url: tab.url },
      video,
      new Date().toISOString(),
      newClientContextId()
    );
    currentPayload = payload;
    renderPreview(payload);
    elements.send.disabled = false;
    setText(elements.actionMessage, video.videoAvailable
      ? '已获取网页信息；视频播放位置可读（若为 null 则页面未暴露）。'
      : '已获取网页信息；当前页面未发现可读取的 HTML5 video，视频信息标记为不可用。');
  } catch (error) {
    currentPayload = null;
    elements.send.disabled = true;
    elements.preview.replaceChildren();
    setText(elements.actionMessage, `获取失败：${error instanceof Error ? error.message : String(error)}`);
    elements.actionMessage.className = 'err';
  } finally {
    elements.collect.disabled = false;
  }
}

async function sendCurrentContext(): Promise<void> {
  if (!currentPayload) {
    return;
  }
  elements.send.disabled = true;
  setText(elements.actionMessage, '正在发送到 MusicBridge…');
  elements.actionMessage.className = '';
  const payload = currentPayload;
  const response = await sendMessage<{ context: WebContextView; deduplicated: boolean }>({
    type: 'SEND_CONTEXT', payload
  });
  setText(elements.actionMessage, response.message ?? (response.ok ? '发送成功' : '发送失败'));
  elements.actionMessage.className = response.ok ? 'ok' : 'err';
  elements.send.disabled = false;
  if (response.ok) {
    await loadContexts();
  }
}

function renderContexts(page: WebContextPage | null): void {
  elements.contexts.replaceChildren();
  if (!page || page.items.length === 0) {
    const empty = document.createElement('p');
    empty.className = 'muted';
    empty.textContent = '暂无已发送的网页上下文。';
    elements.contexts.append(empty);
    return;
  }
  for (const context of page.items) {
    const card = document.createElement('article');
    card.className = 'context-card';
    const title = document.createElement('strong');
    title.textContent = context.pageTitle;
    const url = document.createElement('div');
    url.className = 'muted break';
    url.textContent = context.pageUrl;
    const meta = document.createElement('div');
    meta.className = 'muted';
    meta.textContent = `视频：${context.videoTitle ?? '不可用'} · 位置：${formatPlaybackPosition(context.playbackPositionMs)}`;
    const time = document.createElement('div');
    time.className = 'muted';
    time.textContent = `采集时间：${context.capturedAt ?? '—'}`;
    card.append(title, url, meta, time);
    if (context.recordingId) {
      const linked = document.createElement('div');
      linked.className = 'linked';
      linked.textContent = `已关联曲目：${context.recordingTitle ?? context.recordingId}`;
      const favorite = document.createElement('button');
      favorite.type = 'button';
      favorite.textContent = context.favorite ? '取消收藏' : '快捷收藏';
      favorite.addEventListener('click', () => void toggleFavorite(context));
      const hint = document.createElement('span');
      hint.className = 'muted';
      hint.textContent = ' 可在桌面端曲库查看完整内容';
      linked.append(document.createTextNode(' '), favorite, hint);
      card.append(linked);
    } else {
      const unlinked = document.createElement('div');
      unlinked.className = 'muted';
      unlinked.textContent = '尚未关联曲目：在桌面端确认识别候选时会自动关联当前选中的网页上下文。';
      card.append(unlinked);
    }
    elements.contexts.append(card);
  }
}

async function loadContexts(): Promise<void> {
  const response = await sendMessage<WebContextPage>({ type: 'LIST_CONTEXTS' });
  if (response.ok) {
    renderContexts(response.data ?? null);
  } else {
    renderContexts(null);
  }
}

async function toggleFavorite(context: WebContextView): Promise<void> {
  const response = await sendMessage({
    type: 'SET_FAVORITE', contextId: context.id, favorite: !context.favorite
  });
  setText(elements.actionMessage, response.message ?? '');
  elements.actionMessage.className = response.ok ? 'ok' : 'err';
  if (response.ok) {
    await loadContexts();
  }
}

elements.saveSettings.addEventListener('click', () => void saveSettings());
elements.collect.addEventListener('click', () => void collectCurrentPage());
elements.send.addEventListener('click', () => void sendCurrentContext());
elements.refreshContexts.addEventListener('click', () => void loadContexts());

void (async () => {
  await loadSettings();
  await refreshStatus();
  await loadContexts();
})();
