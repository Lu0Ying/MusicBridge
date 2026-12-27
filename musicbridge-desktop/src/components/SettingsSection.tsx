import { useCallback, useEffect, useState, type ReactNode } from 'react';
import type {
  AcrCloudSettingsUpdate,
  AcrCloudSettingsView,
  LocalMusicSettings,
  ProviderConfigView,
  RuntimeStatus,
  ServiceStatusView
} from '../types';
import { STATE_LABEL } from '../lib/format';
import { formatErrorText } from '../lib/errors';
import { describeAcrCloudStatus } from '../../electron/recognition-policy';

export interface SettingsSectionProps {
  authenticated: boolean;
  backendReady: boolean;
  state: RuntimeStatus['state'];
  /** 浏览器扩展连接与网页上下文面板（由主界面注入） */
  extensionSlot?: ReactNode;
  /** 高级设置（连接配置、后端进程启停等由主界面注入） */
  advancedSlot?: ReactNode;
  /** 本地音乐文件管理面板（由主界面注入，保留全部本地音乐功能） */
  localMusicSlot?: ReactNode;
}

type SettingsTab = 'status' | 'recognition' | 'translation' | 'extension' | 'local';

const SETTINGS_TABS: Array<{ key: SettingsTab; label: string }> = [
  { key: 'status', label: '服务状态' },
  { key: 'recognition', label: '识别服务' },
  { key: 'translation', label: '翻译与 AI' },
  { key: 'extension', label: '浏览器扩展' },
  { key: 'local', label: '本地与高级' }
];

const PROVIDER_LABELS: Record<string, string> = {
  audd: 'AudD（识曲）',
  lrclib: 'LRCLIB（歌词）',
  archiveorg: 'Internet Archive（合法下载来源）',
  argos: 'Argos（本地离线翻译）',
  deepl: 'DeepL（可选在线翻译）',
  'icu4j': 'ICU4J（本地音译）',
  'openai-compatible': 'AI 模型（原创歌词草稿）',
  musicbrainz: 'MusicBrainz（曲目资料）',
  itunes: 'iTunes（曲目资料与封面）',
  acoustid: 'AcoustID（指纹识别）',
  acrcloud: 'ACRCloud（备选识曲）',
  'mock-recognition': 'Mock 识别（仅开发验证）',
  'mock-metadata': 'Mock 资料（仅开发验证）',
  'mock-lyrics': 'Mock 歌词（仅开发验证）',
  'mock-translation': 'Mock 翻译（仅开发验证）',
  'mock-transliteration': 'Mock 音译（仅开发验证）'
};

const CAPABILITY_LABELS: Record<string, string> = {
  RECOGNITION: '识曲',
  METADATA: '曲目资料',
  LYRICS: '歌词',
  TRANSLATION: '翻译',
  TRANSLITERATION: '音译',
  AI_LYRICS: 'AI 歌词',
  DOWNLOAD: '下载'
};

/** 设置：歌词偏好、翻译 Provider/目标语言、DeepL 配置与 Provider 非密钥配置 */
export function SettingsSection(props: SettingsSectionProps): JSX.Element {
  const { authenticated, backendReady, state, extensionSlot, advancedSlot, localMusicSlot } = props;
  const [activeTab, setActiveTab] = useState<SettingsTab>('status');
  const [language, setLanguage] = useState('zh-CN');
  const [preferSynced, setPreferSynced] = useState(true);
  const [translationProvider, setTranslationProvider] = useState('argos');
  const [translationTarget, setTranslationTarget] = useState('zh-CN');
  const [deeplKeyConfigured, setDeeplKeyConfigured] = useState(false);
  const [deeplApiKey, setDeeplApiKey] = useState('');
  const [aiEnabled, setAiEnabled] = useState(false);
  const [aiBaseUrl, setAiBaseUrl] = useState('');
  const [aiModel, setAiModel] = useState('');
  const [aiApiKey, setAiApiKey] = useState('');
  const [aiApiKeyConfigured, setAiApiKeyConfigured] = useState(false);
  const [aiProviderReady, setAiProviderReady] = useState(false);
  const [aiProviderEnabled, setAiProviderEnabled] = useState(false);
  const [aiMissingItems, setAiMissingItems] = useState<string[]>([]);
  const [auddApiKey, setAuddApiKey] = useState('');
  const [auddKeyConfigured, setAuddKeyConfigured] = useState(false);
  const [auddProviderReady, setAuddProviderReady] = useState(false);
  const [auddProviderEnabled, setAuddProviderEnabled] = useState(false);
  const [auddMissingItems, setAuddMissingItems] = useState<string[]>([]);
  const [acrCloudAccessKey, setAcrCloudAccessKey] = useState('');
  const [acrCloudAccessSecret, setAcrCloudAccessSecret] = useState('');
  const [acrCloudHost, setAcrCloudHost] = useState('identify-cn-north-1.acrcloud.cn');
  const [acrCloudView, setAcrCloudView] = useState<AcrCloudSettingsView | null>(null);
  const [providers, setProviders] = useState<ProviderConfigView[]>([]);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const [localSettings, setLocalSettings] = useState<LocalMusicSettings | null>(null);
  const [serviceStatus, setServiceStatus] = useState<ServiceStatusView | null>(null);
  const [serviceStatusError, setServiceStatusError] = useState('');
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
        setError(formatErrorText(outcome.error, '设置加载失败'));
        return;
      }
      setLanguage(outcome.settings.lyrics.language);
      setPreferSynced(outcome.settings.lyrics.preferSynced);
      setTranslationProvider(outcome.settings.translation.provider);
      setTranslationTarget(outcome.settings.translation.targetLanguage);
      setDeeplKeyConfigured(outcome.settings.translation.deeplKeyConfigured);
      setAiEnabled(outcome.settings.aiLyrics.enabled);
      setAiBaseUrl(outcome.settings.aiLyrics.baseUrl ?? '');
      setAiModel(outcome.settings.aiLyrics.model ?? '');
      setAiApiKeyConfigured(outcome.settings.aiLyrics.apiKeyConfigured);
      setAiProviderReady(outcome.settings.aiLyrics.providerReady);
      setAiProviderEnabled(outcome.settings.aiLyrics.providerEnabled);
      setAiMissingItems(outcome.settings.aiLyrics.missingConfigItems);
      setAiApiKey('');
      setAuddKeyConfigured(outcome.settings.recognition.apiKeyConfigured);
      setAuddProviderReady(outcome.settings.recognition.providerReady);
      setAuddProviderEnabled(outcome.settings.recognition.providerEnabled);
      setAuddMissingItems(outcome.settings.recognition.missingConfigItems);
      setAuddApiKey('');
      setAcrCloudView(outcome.settings.acrCloud ?? null);
      setAcrCloudHost(outcome.settings.acrCloud?.host ?? 'identify-cn-north-1.acrcloud.cn');
      setAcrCloudAccessKey('');
      setAcrCloudAccessSecret('');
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
    if (!ready) {
      setServiceStatus(null);
      return;
    }
    setServiceStatusError('');
    window.musicbridge.getServiceStatus()
      .then((outcome) => {
        if (!outcome.ok || !outcome.status) {
          setServiceStatusError(formatErrorText(outcome.error, '服务状态读取失败'));
          return;
        }
        setServiceStatus(outcome.status);
      })
      .catch((err: unknown) =>
        setServiceStatusError(`服务状态读取异常：${err instanceof Error ? err.message : String(err)}`));
  }, [ready]);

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
      // 后端把「提交的 model 为空字符串」视为格式非法；未配置 AI 时不提交这两项，避免一次普通设置保存被拒绝
      const aiUpdate: { enabled: boolean; baseUrl?: string; model?: string; apiKey?: string } = {
        enabled: aiEnabled
      };
      if (aiBaseUrl.trim()) {
        aiUpdate.baseUrl = aiBaseUrl.trim();
      }
      if (aiModel.trim()) {
        aiUpdate.model = aiModel.trim();
      }
      if (aiApiKey.trim()) {
        aiUpdate.apiKey = aiApiKey.trim();
      }
      const acrCloudUpdate: AcrCloudSettingsUpdate = { host: acrCloudHost.trim() };
      if (acrCloudAccessKey.trim()) {
        acrCloudUpdate.accessKey = acrCloudAccessKey.trim();
      }
      if (acrCloudAccessSecret.trim()) {
        acrCloudUpdate.accessSecret = acrCloudAccessSecret.trim();
      }
      const recognitionUpdate = auddApiKey.trim()
        ? { apiKey: auddApiKey.trim(), acrCloud: acrCloudUpdate }
        : { acrCloud: acrCloudUpdate };
      const outcome = await window.musicbridge.updateSettings(
        { language: language.trim(), preferSynced },
        providers.map((provider) => ({
          providerId: provider.providerId,
          enabled: provider.enabled,
          priority: provider.priority
        })),
        translationUpdate,
        aiUpdate,
        recognitionUpdate
      );
      if (!outcome.ok || !outcome.settings) {
        setError(formatErrorText(outcome.error, '设置保存失败'));
        return;
      }
      setLanguage(outcome.settings.lyrics.language);
      setPreferSynced(outcome.settings.lyrics.preferSynced);
      setTranslationProvider(outcome.settings.translation.provider);
      setTranslationTarget(outcome.settings.translation.targetLanguage);
      setDeeplKeyConfigured(outcome.settings.translation.deeplKeyConfigured);
      setDeeplApiKey('');
      setAiEnabled(outcome.settings.aiLyrics.enabled);
      setAiBaseUrl(outcome.settings.aiLyrics.baseUrl ?? '');
      setAiModel(outcome.settings.aiLyrics.model ?? '');
      setAiApiKeyConfigured(outcome.settings.aiLyrics.apiKeyConfigured);
      setAiProviderReady(outcome.settings.aiLyrics.providerReady);
      setAiProviderEnabled(outcome.settings.aiLyrics.providerEnabled);
      setAiMissingItems(outcome.settings.aiLyrics.missingConfigItems);
      setAiApiKey('');
      setAuddKeyConfigured(outcome.settings.recognition.apiKeyConfigured);
      setAuddProviderReady(outcome.settings.recognition.providerReady);
      setAuddProviderEnabled(outcome.settings.recognition.providerEnabled);
      setAuddMissingItems(outcome.settings.recognition.missingConfigItems);
      setAuddApiKey('');
      setAcrCloudView(outcome.settings.acrCloud ?? null);
      setAcrCloudHost(outcome.settings.acrCloud?.host ?? 'identify-cn-north-1.acrcloud.cn');
      setAcrCloudAccessKey('');
      setAcrCloudAccessSecret('');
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

  const auddProvider = providers.find((provider) => provider.providerId === 'audd');
  const acrCloudProvider = providers.find((provider) => provider.providerId === 'acrcloud');
  const acrCloudStatus = describeAcrCloudStatus({
    configReady: acrCloudView?.configReady ?? false,
    enabled: acrCloudProvider?.enabled ?? false,
    missingConfigItems: acrCloudView?.missingConfigItems ?? [],
    accessKeyConfigured: acrCloudView?.accessKeyConfigured ?? false,
    accessSecretConfigured: acrCloudView?.accessSecretConfigured ?? false,
    accessKeyTyped: acrCloudAccessKey,
    accessSecretTyped: acrCloudAccessSecret,
    hostTyped: acrCloudHost
  });
  const auddStatusText = auddProvider
    ? auddProvider.configReady
      ? auddProvider.enabled ? '已配置并启用' : '已配置，未启用'
      : `未配置（缺少：${auddProvider.missingConfigItems.join('、') || 'api-key'}）`
    : '读取中…';

  return (
    <div className="settings-page">
      <div className="settings-toolbar">
        <div className="tabs" role="tablist" aria-label="设置分类">
          {SETTINGS_TABS.map((tab) => (
            <button
              key={tab.key}
              type="button"
              role="tab"
              aria-selected={activeTab === tab.key}
              className={`tab${activeTab === tab.key ? ' active' : ''}`}
              onClick={() => setActiveTab(tab.key)}
            >
              {tab.label}
            </button>
          ))}
        </div>
        <div className="toolbar-meta">
          <button
            type="button"
            className="ghost-button"
            disabled={!ready || loading || saving}
            onClick={() => void load()}
          >
            {loading ? '加载中…' : '重新加载'}
          </button>
          <button
            type="button"
            className="primary-pill"
            disabled={!ready || loading || saving || !language.trim() || !translationTarget.trim()}
            onClick={() => void save()}
          >
            {saving ? '保存中…' : '保存设置'}
          </button>
        </div>
      </div>

      {!authenticated ? <p className="skipped">未登录：请先登录。</p> : null}
      {!backendReady ? <p className="failure">后端未连接（{STATE_LABEL[state]}）：设置加载与保存已停用。</p> : null}
      {error ? <p className="failure">{error}</p> : null}
      {notice ? <p className="notice">{notice}</p> : null}

      {activeTab === 'status' ? (
        <div className="settings-stack">
          <section className="settings-section">
            <div className="section-head">
              <h3>本地服务</h3>
              <span className={`status-pill status-${(serviceStatus?.backend ?? 'down').toLowerCase() === 'up' ? 'succeeded' : 'failed'}`}>
                {serviceStatus ? (serviceStatus.backend === 'UP' ? '运行正常' : serviceStatus.backend) : backendReady ? '运行正常' : STATE_LABEL[state]}
              </span>
            </div>
            {serviceStatusError ? <p className="failure">{serviceStatusError}</p> : null}
            <div className="info-list">
              <div className="info-row">
                <span>本地后端</span>
                <strong>{serviceStatus ? `${serviceStatus.backend} · 仅本机回环访问` : STATE_LABEL[state]}</strong>
              </div>
              <div className="info-row">
                <span>数据库（MySQL）</span>
                <strong>{serviceStatus ? `${serviceStatus.database.status} · ${serviceStatus.database.detail}` : '读取中…'}</strong>
              </div>
              <div className="info-row">
                <span>浏览器扩展配对</span>
                <strong>{serviceStatus ? (serviceStatus.extensionPairingConfigured ? '已配置本地配对令牌' : '尚未生成配对令牌') : '读取中…'}</strong>
              </div>
              <div className="info-row">
                <span>本地音乐目录</span>
                <span className="value-path">{localSettings ? localSettings.downloadDirectory : '读取中…'}</span>
              </div>
            </div>
          </section>

          <section className="settings-section">
            <h3>功能可用性</h3>
            <div className="info-list">
              <div className="info-row">
                <span>识曲服务（AudD）</span>
                <strong className={auddProvider?.configReady ? 'text-ok' : 'text-muted'}>{auddStatusText}</strong>
              </div>
              <div className="info-row">
                <span>歌词翻译（Argos 本地）</span>
                <strong className={serviceStatus?.argosModel.available ? 'text-ok' : 'text-muted'}>
                  {serviceStatus
                    ? serviceStatus.argosModel.available
                      ? `可用（${serviceStatus.argosModel.sampleSourceLanguage}→${serviceStatus.argosModel.sampleTargetLanguage}）`
                      : `不可用 · ${serviceStatus.argosModel.reason ?? 'MODEL_MISSING'}`
                    : '读取中…'}
                </strong>
              </div>
              <div className="info-row">
                <span>DeepL 在线翻译（可选）</span>
                <strong className={deeplKeyConfigured ? 'text-ok' : 'text-muted'}>
                  {deeplKeyConfigured ? '已配置 Key（不会回显）' : '未配置'} · {deeplProvider?.enabled ? '已启用' : '默认关闭'}
                </strong>
              </div>
              <div className="info-row">
                <span>AI 原创歌词草稿</span>
                <strong className={aiProviderReady ? 'text-ok' : 'text-muted'}>
                  {aiProviderReady
                    ? `配置就绪 · ${aiEnabled ? '已启用' : '功能默认关闭'}`
                    : `未配置完整（缺少：${aiMissingItems.join('、') || 'base-url/model'}） · 功能默认关闭`}
                </strong>
              </div>
              <div className="info-row">
                <span>试听合规开关</span>
                <strong>{serviceStatus ? `${serviceStatus.preview.enabled ? '已启用' : '默认关闭'} · ${serviceStatus.preview.detail}` : '读取中…'}</strong>
              </div>
            </div>
            <p className="hint">
              未配置的可选项不会阻止其他功能启动；密钥仅保存在后端，不会在此回显。试听与 AI 歌词草稿默认关闭。
            </p>
          </section>
        </div>
      ) : null}

      {activeTab === 'recognition' ? (
        <div className="settings-stack">
          <section className="settings-section">
            <div className="section-head">
              <h3>识曲服务（AudD）</h3>
              <span className={`mini-status ${auddProvider?.configReady ? 'ok' : ''}`}>
                {auddProviderReady ? '配置就绪' : '配置不完整'}
                {auddProviderEnabled ? ' · 已启用' : ' · 未启用'}
              </span>
            </div>
            <p className="hint">
              识曲默认使用 AudD；不填 Token 也能正常启动应用，仅识曲功能会提示未配置。
              Token 只提交给后端保存，不会回显，也不会写入日志。
            </p>
            <div className="form-row">
              <label htmlFor="settings-audd-key">AudD API Token</label>
              <div className="control">
                <input
                  id="settings-audd-key"
                  type="password"
                  autoComplete="off"
                  value={auddApiKey}
                  maxLength={512}
                  placeholder={auddKeyConfigured ? '已配置（留空保持不变）' : '输入 Token 后保存到后端'}
                  disabled={!ready || loading || saving}
                  onChange={(event) => setAuddApiKey(event.target.value)}
                />
                <p className="field-hint">
                  {auddKeyConfigured ? '后端已配置 AudD Token（不会回显）。' : '尚未配置 AudD Token，识曲功能暂不可用。'}
                  {auddMissingItems.length > 0 ? ` 缺少：${auddMissingItems.join('、')}` : ''}
                </p>
              </div>
            </div>
          </section>

          <section className="settings-section">
            <div className="section-head">
              <h3>识曲备用服务（ACRCloud）</h3>
              <span className={`mini-status ${acrCloudStatus.enableAllowed ? 'ok' : ''}`}>
                {acrCloudStatus.badge}
              </span>
            </div>
            <p className="hint">
              AudD 无匹配或配额耗尽时自动切换到 ACRCloud；优先级固定为 AudD(100) → ACRCloud(110)。
              凭据仅保存在本机后端，不会回显或写入日志；留空表示保持已保存值。
            </p>
            <div className="form-row">
              <label className="switch-label" htmlFor="settings-acrcloud-enabled">
                <input
                  id="settings-acrcloud-enabled"
                  type="checkbox"
                  checked={acrCloudStatus.enableAllowed && (acrCloudProvider?.enabled ?? false)}
                  disabled={!ready || loading || saving || !acrCloudProvider || !acrCloudStatus.enableAllowed}
                  onChange={(event) => updateProvider('acrcloud', { enabled: event.target.checked })}
                />
                启用 ACRCloud 备用识别
              </label>
            </div>
            <div className="form-row">
              <label htmlFor="settings-acrcloud-host">Host</label>
              <div className="control">
                <input
                  id="settings-acrcloud-host"
                  value={acrCloudHost}
                  maxLength={255}
                  placeholder="identify-cn-north-1.acrcloud.cn"
                  disabled={!ready || loading || saving}
                  onChange={(event) => setAcrCloudHost(event.target.value)}
                />
              </div>
            </div>
            <div className="form-row">
              <label htmlFor="settings-acrcloud-key">Access Key</label>
              <div className="control">
                <input
                  id="settings-acrcloud-key"
                  type="password"
                  autoComplete="off"
                  value={acrCloudAccessKey}
                  maxLength={512}
                  placeholder={acrCloudView?.accessKeyConfigured ? '已配置（留空保持不变）' : '输入 Access Key'}
                  disabled={!ready || loading || saving}
                  onChange={(event) => setAcrCloudAccessKey(event.target.value)}
                />
              </div>
            </div>
            <div className="form-row">
              <label htmlFor="settings-acrcloud-secret">Access Secret</label>
              <div className="control">
                <input
                  id="settings-acrcloud-secret"
                  type="password"
                  autoComplete="off"
                  value={acrCloudAccessSecret}
                  maxLength={512}
                  placeholder={acrCloudView?.accessSecretConfigured ? '已配置（留空保持不变）' : '输入 Access Secret'}
                  disabled={!ready || loading || saving}
                  onChange={(event) => setAcrCloudAccessSecret(event.target.value)}
                />
                <p className="field-hint">{acrCloudStatus.hint}</p>
              </div>
            </div>
          </section>

          <section className="settings-section">
            <h3>其他识别与来源服务</h3>
            <div className="info-list">
              <div className="info-row">
                <span>本地歌词（LRCLIB）</span>
                <strong className="text-ok">默认启用 · 无需 Key</strong>
              </div>
              <div className="info-row">
                <span>合法下载来源（Internet Archive）</span>
                <strong className="text-ok">默认启用 · 无需 Key</strong>
              </div>
              <div className="info-row">
                <span>浏览器扩展采集</span>
                <strong>{serviceStatus?.extensionPairingConfigured ? '本机配对令牌已配置' : '尚未生成配对令牌'}</strong>
              </div>
            </div>
          </section>

          <details className="advanced-box">
            <summary>高级：Provider 启用与优先级</summary>
            <div className="advanced-body">
              {!loaded && !loading ? <p className="skipped">尚未加载设置。</p> : null}
              {loading ? <p className="skipped">设置加载中…</p> : null}
              {providers.length > 0 ? (
                <div className="provider-list">
                  {providers.map((provider) => (
                    <div className="provider-row" key={provider.providerId}>
                      <div className="provider-main">
                        <strong>{PROVIDER_LABELS[provider.providerId] ?? provider.providerId}</strong>
                        <span className="muted-text">
                          {CAPABILITY_LABELS[provider.capability] ?? provider.capability} · {provider.providerId}
                        </span>
                      </div>
                      <div className="provider-flags">
                        <span className={`tag ${provider.configReady ? 'status-succeeded' : 'status-failed'}`}>
                          {provider.configReady ? '配置就绪' : '配置不完整'}
                        </span>
                        {provider.runtimeDisabled ? <span className="tag">运行时停用</span> : null}
                      </div>
                      <label className="ack inline">
                        <input
                          type="checkbox"
                          checked={provider.enabled}
                          disabled={!ready || saving}
                          onChange={(event) =>
                            updateProvider(provider.providerId, { enabled: event.target.checked })
                          }
                        />
                        启用
                      </label>
                      <label className="priority-field">
                        优先级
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
                      {provider.missingConfigItems.length > 0 ? (
                        <p className="field-hint">缺少：{provider.missingConfigItems.join('、')}</p>
                      ) : null}
                      {provider.runtimeDisableReason ? (
                        <p className="field-hint">停用原因：{provider.runtimeDisableReason}</p>
                      ) : null}
                    </div>
                  ))}
                </div>
              ) : null}
            </div>
          </details>
        </div>
      ) : null}

      {activeTab === 'translation' ? (
        <div className="settings-stack">
          <section className="settings-section">
            <h3>歌词与翻译</h3>
            <div className="form-grid">
              <div className="form-row">
                <label htmlFor="settings-lyrics-language">歌词语言偏好</label>
                <div className="control">
                  <input
                    id="settings-lyrics-language"
                    value={language}
                    maxLength={16}
                    placeholder="例如 zh-CN / zh-TW / en / ja"
                    disabled={!ready || loading || saving}
                    onChange={(event) => setLanguage(event.target.value)}
                  />
                </div>
              </div>
              <div className="form-row">
                <label htmlFor="settings-translation-provider">翻译来源</label>
                <div className="control">
                  <select
                    id="settings-translation-provider"
                    value={translationProvider}
                    disabled={!ready || loading || saving}
                    onChange={(event) => setTranslationProvider(event.target.value)}
                  >
                    <option value="argos">Argos（本地离线，默认）</option>
                    <option value="deepl">DeepL（在线，需配置 Key）</option>
                  </select>
                  <label className="ack inline">
                    <input
                      type="checkbox"
                      checked={preferSynced}
                      disabled={!ready || loading || saving}
                      onChange={(event) => setPreferSynced(event.target.checked)}
                    />
                    优先显示逐行同步歌词
                  </label>
                </div>
              </div>
              <div className="form-row">
                <label htmlFor="settings-translation-language">目标翻译语言</label>
                <div className="control">
                  <input
                    id="settings-translation-language"
                    value={translationTarget}
                    maxLength={16}
                    placeholder="例如 zh-CN / en / ja"
                    disabled={!ready || loading || saving}
                    onChange={(event) => setTranslationTarget(event.target.value)}
                  />
                </div>
              </div>
            </div>
          </section>

          <section className="settings-section">
            <div className="section-head">
              <h3>DeepL 在线翻译（可选）</h3>
              <label className="switch-label">
                <input
                  type="checkbox"
                  checked={deeplProvider?.enabled ?? false}
                  disabled={!ready || saving || !deeplProvider}
                  onChange={(event) => updateProvider('deepl', { enabled: event.target.checked })}
                />
                启用 DeepL
              </label>
            </div>
            <p className="hint">默认关闭。只有主动启用并填写 API Key，且将翻译来源切换为 DeepL 后才会发起在线请求。</p>
            <div className="form-row">
              <label htmlFor="settings-deepl-key">DeepL API Key</label>
              <div className="control">
                <input
                  id="settings-deepl-key"
                  type="password"
                  autoComplete="off"
                  value={deeplApiKey}
                  maxLength={256}
                  placeholder={deeplKeyConfigured ? '已配置（留空保持不变）' : '输入 Key 后保存到后端'}
                  disabled={!ready || loading || saving}
                  onChange={(event) => setDeeplApiKey(event.target.value)}
                />
                <p className="field-hint">
                  {deeplKeyConfigured ? '后端已配置 DeepL Key（不会回显）。' : '尚未配置 DeepL Key。'}
                </p>
              </div>
            </div>
          </section>

          <section className="settings-section">
            <div className="section-head">
              <h3>AI 原创歌词草稿</h3>
              <label className="switch-label">
                <input
                  type="checkbox"
                  checked={aiEnabled}
                  disabled={!ready || loading || saving}
                  onChange={(event) => setAiEnabled(event.target.checked)}
                />
                启用 AI 歌词生成
              </label>
            </div>
            <p className="hint">
              AI 歌词生成默认关闭，只在你主动点击生成时调用配置的模型服务；结果只作为原创歌词草稿（AI_DRAFT），
              不会覆盖原始歌词、翻译或音译，也不支持还原或仿写已有歌曲歌词。接口兼容 OpenAI Chat Completions。
            </p>
            <div className="form-grid">
              <div className="form-row">
                <label htmlFor="settings-ai-base-url">模型服务 Base URL</label>
                <div className="control">
                  <input
                    id="settings-ai-base-url"
                    value={aiBaseUrl}
                    maxLength={512}
                    placeholder="例如 https://api.example.com/v1 或 http://127.0.0.1:11434/v1"
                    disabled={!ready || loading || saving}
                    onChange={(event) => setAiBaseUrl(event.target.value)}
                  />
                </div>
              </div>
              <div className="form-row">
                <label htmlFor="settings-ai-model">模型名称</label>
                <div className="control">
                  <input
                    id="settings-ai-model"
                    value={aiModel}
                    maxLength={128}
                    placeholder="例如 gpt-4o-mini / local-model"
                    disabled={!ready || loading || saving}
                    onChange={(event) => setAiModel(event.target.value)}
                  />
                </div>
              </div>
              <div className="form-row">
                <label htmlFor="settings-ai-key">模型服务 API Key</label>
                <div className="control">
                  <input
                    id="settings-ai-key"
                    type="password"
                    autoComplete="off"
                    value={aiApiKey}
                    maxLength={512}
                    placeholder={aiApiKeyConfigured ? '已配置（留空保持不变）' : '本机回环服务可免 Key'}
                    disabled={!ready || loading || saving}
                    onChange={(event) => setAiApiKey(event.target.value)}
                  />
                  <p className="field-hint">
                    {aiApiKeyConfigured ? '后端已配置模型 API Key（不会回显）。' : '尚未配置模型 API Key（本机回环服务可免 Key）。'}
                    {' '}Provider 状态：{aiProviderReady ? '配置就绪' : '配置不完整'}
                    {aiProviderEnabled ? ' · 已启用' : ' · 未启用'}
                    {aiMissingItems.length > 0 ? ` · 缺少：${aiMissingItems.join('、')}` : ''}
                  </p>
                </div>
              </div>
            </div>
          </section>

          <div className="settings-save-row">
            <span className="muted-text">修改后请保存，设置会写入本机后端并在重启后保留。</span>
            <button
              type="button"
              className="primary-pill"
              disabled={!ready || loading || saving || !language.trim() || !translationTarget.trim()}
              onClick={() => void save()}
            >
              {saving ? '保存中…' : '保存设置'}
            </button>
          </div>
        </div>
      ) : null}

      {activeTab === 'extension' ? (
        <div className="settings-stack">
          <section className="settings-section extension-connection">
            {extensionSlot ?? <p className="skipped">扩展连接面板不可用。</p>}
          </section>
        </div>
      ) : null}

      {activeTab === 'local' ? (
        <div className="settings-stack">
          <section className="settings-section">
            <h3>本地音乐保存目录</h3>
            <p className="hint">
              目录仅保存在本机用户配置中，不写入后端数据库；下载与文件保存只在主进程执行。
            </p>
            {localError ? <p className="failure">{localError}</p> : null}
            {localNotice ? <p className="notice">{localNotice}</p> : null}
            <div className="form-row">
              <label htmlFor="settings-local-music-directory">保存目录</label>
              <div className="control">
                <div className="input-with-actions">
                  <input
                    id="settings-local-music-directory"
                    value={localDirectory}
                    maxLength={512}
                    placeholder={localSettings?.defaultDirectory ?? '选择或输入绝对路径'}
                    disabled={localBusy}
                    onChange={(event) => setLocalDirectory(event.target.value)}
                  />
                  <button type="button" className="ghost-button" disabled={localBusy} onClick={() => void chooseLocalDirectory()}>
                    选择目录
                  </button>
                  <button
                    type="button"
                    className="primary-pill"
                    disabled={localBusy || !localDirectory.trim()}
                    onClick={() => void saveLocalDirectory()}
                  >
                    保存目录
                  </button>
                </div>
                <p className="field-hint">
                  {localSettings
                    ? `${localSettings.configured ? '已自定义保存目录' : '当前使用默认目录'} · 默认：${localSettings.defaultDirectory}`
                    : '尚未加载目录设置。'}
                </p>
              </div>
            </div>
          </section>

          {localMusicSlot ? (
            <section className="settings-section local-music-section">
              {localMusicSlot}
            </section>
          ) : null}

          <details className="advanced-box">
            <summary>高级：连接配置与后端进程</summary>
            <div className="advanced-body">
              {advancedSlot ?? <p className="skipped">高级设置暂不可用。</p>}
            </div>
          </details>
        </div>
      ) : null}
    </div>
  );
}
