export interface LayoutOriginalLine {
  lineNo: number;
  startMs: number | null;
  endMs: number | null;
  text: string;
}

export interface LayoutVariantLine {
  lineNo: number;
  text: string;
}

export interface AlignedLyricRow {
  lineNo: number;
  startMs: number | null;
  endMs: number | null;
  original: string;
  translation: string | null;
  transliteration: string | null;
  translationMissing: boolean;
  transliterationMissing: boolean;
}

/** 普通歌词逻辑行：按后端约定拆分并剔除非空行以外的空白行，行号从 1 递增 */
export function plainLyricLines(plainText: string | null): LayoutOriginalLine[] {
  if (!plainText) {
    return [];
  }
  const rows: LayoutOriginalLine[] = [];
  let lineNo = 1;
  for (const raw of plainText.split(/\r?\n/)) {
    const text = raw.trim();
    if (!text) {
      continue;
    }
    rows.push({ lineNo: lineNo++, startMs: null, endMs: null, text });
  }
  return rows;
}

/**
 * 原文、翻译、音译按 lineNo 逐行对齐；缺失的变体行不会丢失原文行。
 * 时间戳完全沿用原文行，不因变体文本长度或格式改变。
 */
export function alignLyricRows(
  originalLines: readonly LayoutOriginalLine[],
  plainText: string | null,
  translationLines: readonly LayoutVariantLine[] | null,
  transliterationLines: readonly LayoutVariantLine[] | null
): AlignedLyricRow[] {
  const base = originalLines.length > 0 ? originalLines : plainLyricLines(plainText);
  const translationMap = translationLines === null
    ? null
    : new Map(translationLines.map((line) => [line.lineNo, line.text]));
  const transliterationMap = transliterationLines === null
    ? null
    : new Map(transliterationLines.map((line) => [line.lineNo, line.text]));
  return base.map((line) => {
    const translation = translationMap ? translationMap.get(line.lineNo) ?? null : null;
    const transliteration = transliterationMap ? transliterationMap.get(line.lineNo) ?? null : null;
    return {
      lineNo: line.lineNo,
      startMs: line.startMs,
      endMs: line.endMs,
      original: line.text,
      translation,
      transliteration,
      translationMissing: translationMap !== null && translation === null,
      transliterationMissing: transliterationMap !== null && transliteration === null
    };
  });
}

export interface VariantSummaryInput {
  kind: string;
  language: string | null;
  scheme: string | null;
  provider: string | null;
  cached: boolean;
  partial: boolean;
}

export function lyricUnavailableMessage(
  reason: string | null,
  detail: string | null,
  retryAfterSeconds: number | null
): string {
  switch (reason) {
    case 'NO_LYRICS':
      return '未找到匹配歌词。';
    case 'LYRICS_NOT_AVAILABLE':
      return detail || '请先获取原歌词。';
    case 'UPSTREAM_LIMITED':
      return `歌词来源限流，请稍后重试${retryAfterSeconds ? `（约 ${retryAfterSeconds} 秒）` : ''}。`;
    case 'PROVIDER_UNAVAILABLE':
      return detail || '歌词来源暂不可用，请稍后重试。';
    case 'PROVIDER_DISABLED':
      return detail || '翻译 Provider 未启用。';
    case 'MODEL_MISSING':
      return detail || '当前环境尚未安装对应语言模型，无法完成翻译。';
    case 'ARGOS_NOT_INSTALLED':
      return detail || '本地 Argos 翻译组件未安装，无法完成离线翻译。';
    case 'QUOTA_EXCEEDED':
      return '翻译服务额度已用尽，请检查服务额度。';
    case 'TRANSLATION_TIMEOUT':
      return detail || '翻译服务响应超时，请检查网络后重试。';
    case 'TRANSLATION_NETWORK_ERROR':
      return detail || '无法连接翻译服务，请检查网络后重试。';
    case 'UNSUPPORTED_LANGUAGE_PAIR':
      return detail || '当前语言对不受支持。';
    case 'SAME_LANGUAGE':
      return detail || '歌词已是目标语言，无需翻译。';
    case 'API_KEY_MISSING':
      return detail || 'DeepL 未配置 API Key。';
    case 'AUTH_FAILED':
      return detail || 'DeepL 鉴权失败，请检查 API Key。';
    case 'TRANSLATION_FAILED':
      return detail || '所有歌词行翻译失败。';
    case 'TRANSLITERATION_UNSUPPORTED':
      return detail || '当前歌词语言不支持音译（仅支持中文拼音与日文罗马音）。';
    case 'TRANSLITERATION_FAILED':
      return detail || '所有歌词行音译失败。';
    case 'TRANSLITERATION_UNAVAILABLE':
      return detail || '音译能力当前不可用。';
    case 'VARIANT_PERSIST_FAILED':
      return detail || '翻译或音译结果已生成，但保存到本地失败，本次仍可查看。';
    case 'MOCK_RESULT_NOT_USABLE':
      return '示例结果不可用，不作为正式结果展示。';
    default:
      return detail || '暂不可用。';
  }
}

export function lyricVariantSummary(variant: VariantSummaryInput): string {
  const parts: string[] = [];
  if (variant.kind === 'TRANSLATION') {
    parts.push(`翻译（${variant.language ?? '未知语言'}）`);
  } else {
    parts.push(`音译（${variant.scheme ?? '未知方案'}）`);
  }
  if (variant.provider) {
    const providerLabel = variant.provider === 'local-script' ? '本地繁简转换' : variant.provider;
    parts.push(`来源 ${providerLabel}`);
  }
  parts.push(variant.cached ? '已缓存' : '已生成');
  if (variant.partial) {
    parts.push('部分行失败');
  }
  return parts.join(' · ');
}
