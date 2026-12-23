import { useCallback, useEffect, useState } from 'react';
import type { ProviderConfigView, RuntimeStatus } from '../types';
import { STATE_LABEL } from '../lib/format';

export interface SettingsSectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
}

/** 设置：歌词偏好 + Provider 非密钥配置（enabled/priority），密钥只在后端环境变量中配置 */
export function SettingsSection(props: SettingsSectionProps): JSX.Element {
  const { authenticated, backendReady, state } = props;
  const [language, setLanguage] = useState('zh-CN');
  const [preferSynced, setPreferSynced] = useState(true);
  const [providers, setProviders] = useState<ProviderConfigView[]>([]);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [loaded, setLoaded] = useState(false);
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

  async function save(): Promise<void> {
    if (!ready) {
      return;
    }
    setSaving(true);
    setError('');
    setNotice('');
    try {
      const outcome = await window.musicbridge.updateSettings(
        { language: language.trim(), preferSynced },
        providers.map((provider) => ({
          providerId: provider.providerId,
          enabled: provider.enabled,
          priority: provider.priority
        }))
      );
      if (!outcome.ok || !outcome.settings) {
        setError(`设置保存失败：${outcome.error?.kind ?? 'UNKNOWN'} · ${outcome.error?.message ?? '未知错误'}`);
        return;
      }
      setLanguage(outcome.settings.lyrics.language);
      setPreferSynced(outcome.settings.lyrics.preferSynced);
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

  return (
    <section>
      <h2>设置</h2>
      <p className="hint">
        歌词偏好保存在后端并按用户隔离；Provider 配置复用现有 Provider 体系，只允许调整启用开关与优先级，
        API 密钥仅由后端环境变量配置，桌面端不读取也不显示。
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
                <p className="hint">缺少配置项：{provider.missingConfigItems.join('、')}（请在本地环境变量中配置）</p>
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
        <button type="button" disabled={!ready || loading || saving || !language.trim()} onClick={() => void save()}>
          {saving ? '保存中…' : '保存设置'}
        </button>
      </div>
    </section>
  );
}
