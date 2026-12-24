interface ChromeStorageArea {
  get(keys: string[], callback: (items: Record<string, unknown>) => void): void;
  set(items: Record<string, unknown>, callback?: () => void): void;
}

interface ChromeTab {
  id?: number;
  title?: string;
  url?: string;
}

interface ChromeRuntime {
  sendMessage(message: unknown, callback: (response: unknown) => void): void;
  onMessage: {
    addListener(listener: (message: unknown, sender: unknown, sendResponse: (response: unknown) => void) => boolean | void): void;
  };
}

interface ChromeTabs {
  query(queryInfo: { active: boolean; currentWindow: boolean }, callback: (tabs: ChromeTab[]) => void): void;
}

interface ChromeScripting {
  executeScript<T>(injection: {
    target: { tabId: number };
    func: () => T;
  }, callback: (results: Array<{ result?: T }>) => void): void;
}

interface ChromeLastError {
  message?: string;
}

interface ChromeNamespace {
  runtime: ChromeRuntime;
  storage: { local: ChromeStorageArea };
  tabs: ChromeTabs;
  scripting: ChromeScripting;
  runtimeLastError?: ChromeLastError;
}

declare const chrome: ChromeNamespace;
