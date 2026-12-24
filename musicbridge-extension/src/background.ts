import { createMessageHandler } from './background-core.js';
import type { StorageLike } from './types.js';

const storage: StorageLike = {
  get(keys: string[]): Promise<Record<string, unknown>> {
    return new Promise((resolve) => {
      chrome.storage.local.get(keys, (items) => resolve(items ?? {}));
    });
  },
  set(items: Record<string, unknown>): Promise<void> {
    return new Promise((resolve) => {
      chrome.storage.local.set(items, () => resolve());
    });
  }
};

const handleMessage = createMessageHandler({ storage, fetchImpl: fetch });

chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
  handleMessage(message)
    .then((response) => sendResponse(response))
    .catch((error) => sendResponse({
      ok: false,
      code: 'INTERNAL_ERROR',
      message: error instanceof Error ? error.message : String(error)
    }));
  return true;
});
