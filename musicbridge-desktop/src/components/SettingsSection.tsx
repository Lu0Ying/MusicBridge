import { useCallback, useEffect, useState } from 'react';
import type { LocalMusicSettings, ProviderConfigView, RuntimeStatus } from '../types';
import { STATE_LABEL } from '../lib/format';

export interface SettingsSectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
}

/** 设置：歌词偏好、翻译 Provider/目标语言、DeepL 配置与 Provider 非密钥配置 */
export function SettingsSection(props: SettingsSectionProps): JSX.Element {
  const { authenticated, backendReady, state } = props;
  const [language, setLanguage] = useState('zh-CN');
  const [preferSynced, setPreferSynced] = useState(true);
  const [translationProvider, setTranslationProvider] = useState('argos');
  const [translationTarget, setTranslationTarget] = useState('zh-CN');
  const [deeplKeyConfigured, setDeeplKeyConfigured] = useState(false);
  const [deeplApiKey, setDeeplApiKey] = useState('');
  const [providers, setProviders] = useState<ProviderConfigView[]>([]);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const [localSettings, setLocalSettings] = useState<LocalMusicSettings | null>(null);
  const [localDirectory, setLocalDirectory] = useState('');
  const [localBusy, setLocalBusy] = useState(false);
  const [localError, setLocalError] = useState('');
  const [localNotice, setLocalNotice] = useState('');
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const ready = authenticated && backendReady;

  const load = useCallback(async (): Promise<void> => {
    if (!ready) {
      setError('未登录或后端未就绪：设置暂不可加载。');
      return;
    }
    setLoading(true);
    setError('');
    try {
      const outcome = await window.musicbridge.getSettings();
      if (!outcome.ok || !outcome.settings) {
        setError(`设置加载失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`);
        return;
      }
      setLanguage(outcome.settings.lyrics.language);
      setPreferSynced(outcome.settings.lyrics.preferSynced);
      setTranslationProvider(outcome.settings.translation.provider);
      setTranslationTarget(outcome.settings.translation.targetLanguage);
      setDeeplKeyConfigured(outcome.settings.translation.deeplKeyConfigured);
      setProviders(outcome.settings.providers);
      setLoaded(true);
    } catch (err) {
      setError(`设置加载异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setLoading(false);
    }
  }, [ready]);

  useEffect(() => {
    if (ready) {
      void load();
    }
  }, [ready, load]);

  useEffect(() => {
    window.musicbridge.getLocalMusicSettings()
      .then((settings) => {
        setLocalSettings(settings);
        setLocalDirectory(settings.downloadDirectory);
      })
      .catch((err: unknown) =>
        setLocalError(`本地音乐目录加载失败：${err instanceof Error ? err.message : String(err)}`));
  }, []);

  async function chooseLocalDirectory(): Promise<void> {
    setLocalBusy(true);
    setLocalError('');
    setLocalNotice('');
    try {
      const outcome = await window.musicbridge.chooseLocalMusicDirectory();
      if (outcome.settings) {
        setLocalSettings(outcome.settings);
        setLocalDirectory(outcome.settings.downloadDirectory);
      }
      if (outcome.canceled) {
        return;
      }
      if (!outcome.ok) {
        setLocalError(outcome.error ?? '选择目录失败');
        return;
      }
      setLocalNotice('本地音乐保存目录已更新并持久化，重启后仍会保留。');
    } catch (err) {
      setLocalError(`选择目录异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setLocalBusy(false);
    }
  }

  async function saveLocalDirectory(): Promise<void> {
    setLocalBusy(true);
    setLocalError('');
    setLocalNotice('');
    try {
      const outcome = await window.musicbridge.updateLocalMusicSettings(localDirectory);
      if (outcome.settings) {
        setLocalSettings(outcome.settings);
        setLocalDirectory(outcome.settings.downloadDirectory);
      }
      if (!outcome.ok) {
        setLocalError(outcome.error ?? '保存目录失败');
        return;
      }
      setLocalNotice('本地音乐保存目录已保存到本机配置，重启后仍会保留。');
    } catch (err) {
      setLocalError(`保存目录异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setLocalBusy(false);
    }
  }

  async function save(): Promise<void> {
    if (!ready) {
      return;
    }
    setSaving(true);
    setError('');
    setNotice('');
    try {
      const translationUpdate: {
        provider: string;
        targetLanguage: string;
        deeplApiKey?: string;
      } = {
        provider: translationProvider,
        targetLanguage: translationTarget.trim()
      };
      if (deeplApiKey.trim()) {
        translationUpdate.deeplApiKey = deeplApiKey.trim();
      }
      const outcome = await window.musicbridge.updateSettings(
        { language: language.trim(), preferSynced },
        providers.map((provider) => ({
          providerId: provider.providerId,
          enabled: provider.enabled,
          priority: provider.priority
        })),
        translationUpdate
      );
      if (!outcome.ok || !outcome.settings) {
        setError(`设置保存失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`);
        return;
      }
      setLanguage(outcome.settings.lyrics.language);
      setPreferSynced(outcome.settings.lyrics.preferSynced);
      setTranslationProvider(outcome.settings.translation.provider);
      setTranslationTarget(outcome.settings.translation.targetLanguage);
      setDeeplKeyConfigured(outcome.settings.translation.deeplKeyConfigured);
      setDeeplApiKey('');
      setProviders(outcome.settings.providers);
      setNotice('设置已保存，重启后仍会保留。');
    } catch (err) {
      setError(`设置保存异常：${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setSaving(false);
    }
  }

  function updateProvider(providerId: string, patch: Partial<ProviderConfigView>): void {
    setProviders((prev) => prev.map((item) =>
      item.providerId === providerId ? { ...item, ...patch } : item
    ));
  }

  const deeplProvider = providers.find((provider) => provider.providerId === 'deepl');

  return (
    <section>
      <h2>设置</h2>
      <p className="hint">
        歌词偏好与翻译设置保存在后端并按用户隔离；Provider 配置复用现有 Provider 体系。
        Argos 为默认离线翻译，DeepL 默认关闭，必须由用户主动启用并配置 API Key 后才会发起在线请求。
        API Key 仅提交给后端内存/本地数据库保存，接口不会回传，也不会写入日志。
      </p>
      {!authenticated ? <p className="skipped">未登录：请先登录。</p> : null}
      {!backendReady ? <p className="failure">后端未连接（{STATE_LABEL[state]}）：设置加载与保存已停用。</p> : null}
      {error ? <p className="failure">{error}</p> : null}
      {notice ? <p className="notice">{notice}</p> : null}

      <div className="field">
        <label htmlFor="settings-lyrics-language">歌词语言偏好</label>
        <input
          id="settings-lyrics-language"
          value={language}
          maxLength={16}
          placeholder="例如 zh-CN / zh-TW / en / ja"
          disabled={!ready || loading || saving}
          onChange={(event) => setLanguage(event.target.value)}
        />
      </div>
      <label className="ack">
        <input
          type="checkbox"
          checked={preferSynced}
          disabled={!ready || loading || saving}
          onChange={(event) => setPreferSynced(event.target.checked)}
        />
        优先使用逐行同步歌词（preferSynced）
      </label>

      <h3>翻译设置</h3>
      <div className="field">
        <label htmlFor="settings-translation-provider">翻译 Provider</label>
        <select
          id="settings-translation-provider"
          value={translationProvider}
          disabled={!ready || loading || saving}
          onChange={(event) => setTranslationProvider(event.target.value)}
        >
          <option value="argos">Argos（本地离线，默认）</option>
          <option value="deepl">DeepL（在线，需主动启用并配置 Key）</option>
        </select>
      </div>
      <div className="field">
        <label htmlFor="settings-translation-language">目标翻译语言</label>
        <input
          id="settings-translation-language"
          value={translationTarget}
          maxLength={16}
          placeholder="例如 zh-CN / zh-TW / en / ja"
          disabled={!ready || loading || saving}
          onChange={(event) => setTranslationTarget(event.target.value)}
        />
      </div>
      <div className="field">
        <label htmlFor="settings-deepl-key">DeepL API Key（可选，仅后端保存）</label>
        <input
          id="settings-deepl-key"
          type="password"
          autoComplete="off"
          value={deeplApiKey}
          maxLength={256}
          placeholder={deeplKeyConfigured ? '已配置（留空保持不变）' : '未配置，输入后保存到后端'}
          disabled={!ready || loading || saving}
          onChange={(event) => setDeeplApiKey(event.target.value)}
        />
        <p className="hint">
          {deeplKeyConfigured ? '后端已配置 DeepL Key（不会回显）。' : '尚未配置 DeepL Key。'}
        </p>
      </div>
      <label className="ack">
        <input
          type="checkbox"
          checked={deeplProvider?.enabled ?? false}
          disabled={!ready || saving || !deeplProvider}
          onChange={(event) => updateProvider('deepl', { enabled: event.target.checked })}
        />
        启用 DeepL 在线翻译（默认关闭；需同时配置 API Key 并选择 DeepL 作为翻译 Provider）
      </label>

      <h3>本地音乐</h3>
      <p className="hint">
        保存目录仅保存在 Electron 本机用户配置中，不写入后端数据库；下载与文件保存只在主进程执行。
      </p>
      {localError ? <p className="failure">{localError}</p> : null}
      {localNotice ? <p className="notice">{localNotice}</p> : null}
      <div className="field">
        <label htmlFor="settings-local-music-directory">本地音乐保存目录</label>
        <input
          id="settings-local-music-directory"
          value={localDirectory}
          maxLength={512}
          placeholder={localSettings?.defaultDirectory ?? '选择或输入绝对路径'}
          disabled={localBusy}
          onChange={(event) => setLocalDirectory(event.target.value)}
        />
        <p className="hint">
          {localSettings
            ? `${localSettings.configured ? '已自定义保存目录' : '当前使用默认目录'} · 默认：${localSettings.defaultDirectory}`
            : '尚未加载目录设置。'}
        </p>
      </div>
      <div className="actions">
        <button type="button" disabled={localBusy} onClick={() => void chooseLocalDirectory()}>
          选择目录
        </button>
        <button type="button" disabled={localBusy || !localDirectory.trim()} onClick={() => void saveLocalDirectory()}>
          保存目录设置
        </button>
      </div>

      <h3>Provider 配置</h3>
      {!loaded && !loading ? <p className="skipped">尚未加载设置。</p> : null}
      {loading ? <p className="skipped">设置加载中…</p> : null}
      {providers.length > 0 ? (
        <div className="library">
          {providers.map((provider) => (
            <article className="library-item" key={provider.providerId}>
              <header className="library-head">
                <span className="library-title">{provider.providerId}</span>
                <span className="tag">{provider.capability}</span>
                <span className={`tag ${provider.configReady ? 'status-succeeded' : 'status-failed'}`}>
                  {provider.configReady ? '配置就绪' : '配置不完整'}
                </span>
                {provider.runtimeDisabled ? <span className="tag">运行时停用</span> : null}
              </header>
              <div className="actions">
                <label className="ack">
                  <input
                    type="checkbox"
                    checked={provider.enabled}
                    disabled={!ready || saving}
                    onChange={(event) => updateProvider(provider.providerId, { enabled: event.target.checked })}
                  />
                  启用
                </label>
                <label>
                  优先级（数值越小越优先）：
                  <input
                    type="number"
                    min={1}
                    max={9999}
                    value={provider.priority}
                    disabled={!ready || saving}
                    onChange={(event) =>
                      updateProvider(provider.providerId, { priority: Number(event.target.value) || 1 })
                    }
                  />
                </label>
              </div>
              {provider.missingConfigItems.length > 0 ? (
                <p className="hint">缺少配置项：{provider.missingConfigItems.join('、')}（请在设置或本地环境变量中配置）</p>
              ) : null}
              {provider.runtimeDisableReason ? (
                <p className="hint">运行时停用原因：{provider.runtimeDisableReason}</p>
              ) : null}
            </article>
          ))}
        </div>
      ) : null}

      <div className="actions">
        <button type="button" disabled={!ready || loading || saving} onClick={() => void load()}>
          {loading ? '加载中…' : '重新加载设置'}
        </button>
        <button
          type="button"
          disabled={!ready || loading || saving || !language.trim() || !translationTarget.trim()}
          onClick={() => void save()}
        >
          {saving ? '保存中…' : '保存设置'}
        </button>
      </div>
    </section>
  );
}
