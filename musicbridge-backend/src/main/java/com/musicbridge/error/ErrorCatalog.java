package com.musicbridge.error;

import java.util.Map;

/**
 * M7 稳定错误码目录：集中定义中文说明、可重试语义与来源模块。
 * <p>已有 M1–M6 的错误码保持稳定；新增 M7 错误码用于歌词草稿生成与更细的失败分类。</p>
 */
public final class ErrorCatalog {

    public record Definition(boolean known, String message, boolean retryable, String source) {
        static Definition unknown() {
            return new Definition(false, "", false, "backend");
        }
    }

    private static final Map<String, Definition> DEFINITIONS = build();

    private ErrorCatalog() {
    }

    public static Definition lookup(String code) {
        if (code == null) {
            return Definition.unknown();
        }
        return DEFINITIONS.getOrDefault(code, Definition.unknown());
    }

    public static boolean isKnown(String code) {
        return lookup(code).known();
    }

    public static String sourceOf(String code) {
        return lookup(code).source();
    }

    public static String messageOf(String code) {
        Definition definition = lookup(code);
        return definition.known() ? definition.message() : null;
    }

    public static boolean retryable(String code) {
        return lookup(code).retryable();
    }

    public static UserError error(String code, String fallbackMessage) {
        return UserError.fromCode(code, fallbackMessage);
    }

    public static UserError error(String code, String fallbackMessage, Map<String, Object> details) {
        return UserError.fromCode(code, fallbackMessage, null, details);
    }

    private static Map<String, Definition> build() {
        Map<String, Definition> map = new java.util.LinkedHashMap<>();
        register(map, "UNAUTHENTICATED", "登录状态已失效，请重新登录。", false, "auth");
        register(map, "FORBIDDEN", "当前账号无权执行该操作。", false, "auth");
        register(map, "NOT_FOUND", "请求的资源不存在、已过期或不属于当前用户。", false, "backend");
        register(map, "VALIDATION_FAILED", "请求参数不合法，请检查输入后重试。", false, "backend");
        register(map, "INVALID_REQUEST", "请求格式无法解析，请检查后重试。", false, "backend");
        register(map, "INVALID_INPUT", "输入内容不合法，请检查后重试。", false, "recognition");
        register(map, "CONFLICT", "当前状态不允许执行该操作。", false, "backend");
        register(map, "PAYLOAD_TOO_LARGE", "文件超过大小上限。", false, "clips");
        register(map, "UNSUPPORTED_MEDIA_TYPE", "不支持的文件类型或媒体格式。", false, "clips");
        register(map, "RATE_LIMITED", "请求过于频繁，请稍后重试。", true, "backend");
        register(map, "QUEUE_FULL", "请求队列已满，请稍后重试。", true, "recognition");
        register(map, "TOO_MANY_ACTIVE_TASKS", "进行中的识别任务已达上限，请稍后重试。", true, "recognition");
        register(map, "SERVICE_UNAVAILABLE", "服务暂不可用，请稍后重试。", true, "backend");
        register(map, "INTERNAL_ERROR", "服务内部错误，请稍后重试。", true, "backend");
        register(map, "DATABASE_UNAVAILABLE", "本地数据库暂时不可用，请稍后重试。", true, "database");

        // M1 识别
        register(map, "PROVIDER_UNAVAILABLE", "识别服务暂不可用（可能未配置或已禁用），请稍后重试。", true, "recognition");
        register(map, "PROVIDER_CONFIG_ERROR", "尚未配置音乐识别服务，请先完成配置（缺少 API Key 或服务地址）。", false, "recognition");
        register(map, "PROVIDER_AUTH_INVALID", "识别服务 Token 无效或已过期，请检查 API Key 配置。", false, "recognition");
        register(map, "PROVIDER_PERMISSION_DENIED", "识别服务拒绝访问，请检查账号权限或订阅状态。", false, "recognition");
        register(map, "PROVIDER_QUOTA_EXCEEDED", "当前识别服务额度已用完，请检查服务额度。", false, "recognition");
        register(map, "PROVIDER_RATE_LIMITED", "识别请求过于频繁，已被限流，请稍后重试。", true, "recognition");
        register(map, "PROVIDER_TIMEOUT", "识别服务响应超时，请检查网络后重试。", true, "recognition");
        register(map, "PROVIDER_NETWORK_ERROR", "无法连接识别服务，请检查网络后重试。", true, "recognition");
        register(map, "PROVIDER_ERROR", "识别服务返回业务错误，请检查服务状态或请求参数。", false, "recognition");
        register(map, "INVALID_AUDIO", "音频数据无效或格式不受支持，请重新录制或导入。", false, "recognition");
        register(map, "TIMEOUT", "识别任务超过总时限，请重试。", true, "recognition");
        register(map, "BUDGET_EXCEEDED", "本次调用已超出外部服务预算，已停止请求。", true, "recognition");
        register(map, "INTERRUPTED_RESTART", "服务重启导致任务中断，请重新提交。", true, "recognition");
        register(map, "CLIP_EXPIRED", "音频片段已过期或被清理，请重新导入。", false, "clips");
        register(map, "CONSENT_REVOKED", "上传授权已失效，请重新授权。", false, "security");
        register(map, "MOCK_RESULT_NOT_CONFIRMABLE", "Mock 示例结果不是真实识别结果，禁止写入正式曲库。", false, "recognition");
        register(map, "MOCK_RESULT_NOT_USABLE", "示例结果不可用，不作为正式结果展示或保存。", false, "provider");

        // M2 资料补全与试听
        register(map, "METADATA_UNAVAILABLE", "歌曲资料补全来源未配置或暂不可用，请稍后重试。", true, "metadata");
        register(map, "METADATA_NO_MATCH", "未找到与当前识别结果匹配的歌曲资料，已保留识别候选信息。", false, "metadata");
        register(map, "METADATA_CONFLICT", "多个来源资料不一致，已按置信度选择并保留冲突详情。", false, "metadata");
        register(map, "COVER_NOT_FOUND", "该候选没有可用封面。", false, "cover");
        register(map, "COVER_UPSTREAM_FAILED", "封面来源暂不可用，请稍后重试。", true, "cover");
        register(map, "COVER_UPSTREAM_UNREACHABLE", "封面来源当前无法访问，请稍后重试。", true, "cover");
        register(map, "STORE_LINK_MISSING", "未找到该歌曲对应的商店页面链接。", false, "metadata");
        register(map, "TASK_NOT_SUCCEEDED", "识别任务尚未成功完成，无法补全资料或试听。", false, "recognition");
        register(map, "TERMS_UNVERIFIED", "试听来源的使用条款尚未核实，暂不提供试听。", false, "preview");
        register(map, "PREVIEW_ONLY_IN_RECOGNITION", "试听由主界面底部播放器提供（需开启试听合规开关）。", false, "preview");
        register(map, "NO_PREVIEW_FOUND", "该歌曲暂无可用试听资源。", false, "preview");
        register(map, "REGION_NOT_SUPPORTED", "当前地区暂不支持该歌曲试听。", false, "preview");
        register(map, "PROVIDER_UNREACHABLE", "试听来源当前不可用或响应超时，请稍后重试。", true, "preview");
        register(map, "UPSTREAM_LIMITED", "上游服务限流，请稍后重试。", true, "provider");
        register(map, "PREVIEW_NOT_AVAILABLE", "当前候选没有可用试听。", false, "preview");
        register(map, "PREVIEW_EXPIRED", "试听引用已过期，请重新获取。", true, "preview");
        register(map, "PREVIEW_BUSY", "已有试听流在进行中，请稍后重试。", true, "preview");
        register(map, "PREVIEW_UPSTREAM_FAILED", "试听流中断或来源返回异常，请稍后重试。", true, "preview");
        register(map, "PREVIEW_TIMEOUT", "试听来源响应超时，请检查网络后重试。", true, "preview");

        // M3 曲库/歌单/设置
        register(map, "RECORDING_NOT_FOUND", "曲目不存在或不属于当前用户。", false, "library");
        register(map, "PLAYLIST_NOT_FOUND", "歌单不存在或不属于当前用户。", false, "playlist");
        register(map, "PLAYLIST_ITEM_NOT_FOUND", "歌曲不在当前歌单中。", false, "playlist");
        register(map, "DUPLICATE_OPERATION", "重复操作，目标已存在或状态未变化。", false, "backend");

        // M4 歌词
        register(map, "NO_LYRICS", "暂未找到这首歌曲的歌词。", false, "lyrics");
        register(map, "LYRICS_NOT_AVAILABLE", "请先获取原歌词。", false, "lyrics");
        register(map, "LYRICS_TIMEOUT", "歌词来源响应超时，请检查网络后重试。", true, "lyrics");
        register(map, "LYRICS_NETWORK_ERROR", "无法连接歌词来源，请检查网络后重试。", true, "lyrics");
        register(map, "LYRICS_FORMAT_ERROR", "歌词来源返回的数据格式异常，无法解析。", false, "lyrics");
        register(map, "LYRICS_PERSIST_FAILED", "歌词已获取，但保存到本地失败，本次仍可查看。", true, "lyrics");

        // M5 翻译与音译
        register(map, "PROVIDER_DISABLED", "对应的服务 Provider 未启用，请在设置中检查配置。", false, "provider");
        register(map, "MODEL_MISSING", "当前环境尚未安装对应语言模型，无法完成翻译。", false, "translation");
        register(map, "ARGOS_NOT_INSTALLED", "本地 Argos 翻译组件未安装，无法完成离线翻译。", false, "translation");
        register(map, "UNSUPPORTED_LANGUAGE_PAIR", "当前语言对不受支持。", false, "translation");
        register(map, "API_KEY_MISSING", "尚未配置 DeepL API Key，请在设置中填写。", false, "translation");
        register(map, "AUTH_FAILED", "翻译服务鉴权失败，请检查 API Key。", false, "translation");
        register(map, "QUOTA_EXCEEDED", "翻译服务额度已用尽，请检查服务额度。", false, "translation");
        register(map, "TRANSLATION_TIMEOUT", "翻译服务响应超时，请检查网络后重试。", true, "translation");
        register(map, "TRANSLATION_NETWORK_ERROR", "无法连接翻译服务，请检查网络后重试。", true, "translation");
        register(map, "TRANSLATION_FAILED", "翻译结果为空或所有歌词行翻译失败。", true, "translation");
        register(map, "VARIANT_PERSIST_FAILED", "翻译或音译结果已生成，但保存到本地失败，本次仍可查看。", true, "lyrics");
        register(map, "TRANSLITERATION_UNSUPPORTED", "当前歌词语言不支持音译（仅支持中文拼音与日文罗马音）。", false, "transliteration");
        register(map, "TRANSLITERATION_FAILED", "音译结果为空或所有歌词行处理失败。", true, "transliteration");
        register(map, "TRANSLITERATION_UNAVAILABLE", "音译能力当前不可用。", true, "transliteration");

        // M6 下载与本地保存
        register(map, "NO_DOWNLOAD_SOURCE", "当前歌曲没有可用的合法完整音乐下载来源。", false, "download");
        register(map, "DOWNLOAD_NOT_ALLOWED", "来源许可不符合要求或未明确允许完整下载。", false, "download");
        register(map, "LICENSE_NOT_ALLOWED", "来源缺少明确允许下载的许可信息，无法提供下载。", false, "download");
        register(map, "SOURCE_ACCESS_RESTRICTED", "来源访问受限，无法提供完整文件下载。", false, "download");
        register(map, "SOURCE_MISMATCH", "找到的来源与歌曲信息不匹配，未提供下载。", false, "download");
        register(map, "UNSUPPORTED_FORMAT", "来源不支持可下载的目标音频格式。", false, "download");
        register(map, "SOURCE_EXPIRED", "下载来源引用已过期，请重新查询来源。", true, "download");
        register(map, "SOURCE_FORBIDDEN", "来源拒绝访问该文件。", false, "download");
        register(map, "SOURCE_NOT_FOUND", "来源文件不存在或已被移除。", false, "download");
        register(map, "SOURCE_TIMEOUT", "下载来源响应超时，请稍后重试。", true, "download");
        register(map, "NETWORK_ERROR", "下载过程中网络中断，请稍后重试。", true, "download");
        register(map, "UPSTREAM_UNAVAILABLE", "下载来源服务暂不可用，请稍后重试。", true, "download");
        register(map, "SOURCE_HOST_NOT_ALLOWED", "来源域名不在允许范围，已拒绝下载。", false, "download");
        register(map, "REDIRECT_NOT_ALLOWED", "来源重定向到未授权域名，已拒绝下载。", false, "download");
        register(map, "INVALID_SOURCE_URL", "来源地址不符合安全要求。", false, "download");
        register(map, "INVALID_REDIRECT", "来源重定向地址非法。", false, "download");
        register(map, "TOO_MANY_REDIRECTS", "来源重定向次数过多。", false, "download");
        register(map, "INVALID_CONTENT_TYPE", "来源响应不是音频文件（可能返回了错误页面）。", false, "download");
        register(map, "INVALID_FILE_FORMAT", "文件格式校验失败，不是受支持的音频文件。", false, "download");
        register(map, "FORMAT_MISMATCH", "文件格式与来源描述不一致。", false, "download");
        register(map, "EMPTY_FILE", "来源文件为空，无法保存。", false, "download");
        register(map, "SIZE_TOO_LARGE", "文件超过允许大小上限。", false, "download");
        register(map, "SIZE_MISMATCH", "文件大小异常，与来源描述不一致。", false, "download");
        register(map, "INCOMPLETE_FILE", "下载文件不完整，未保存为完成文件。", true, "download");
        register(map, "DOWNLOAD_NOT_CANCELLABLE", "任务已结束，无法取消。", false, "download");
        register(map, "DOWNLOAD_IN_PROGRESS", "下载任务正在执行中。", true, "download");
        register(map, "INVALID_STATE", "任务当前状态不允许执行该操作。", false, "download");
        register(map, "FILE_TOO_LARGE", "来源文件超过大小上限，无法下载。", false, "download");
        register(map, "CLIENT_ABORTED", "下载接收被中断，未保存完整文件。", true, "download");
        register(map, "DOWNLOAD_FAILED", "下载过程发生异常，请稍后重试。", true, "download");
        register(map, "DOWNLOAD_CANCELLED", "下载已取消，可重新发起下载。", true, "download");
        register(map, "LOCAL_SAVE_FAILED", "文件下载完成但保存到本地失败。", true, "local-music");
        register(map, "LOCAL_MUSIC_DIRECTORY_INVALID", "本地音乐保存目录不可用，请重新选择目录。", false, "local-music");
        register(map, "LOCAL_FILE_WRITE_FAILED", "写入本地文件失败，请检查磁盘空间和目录权限。", true, "local-music");
        register(map, "LOCAL_FILE_NAME_CONFLICT", "同名文件处理失败，请检查保存目录。", false, "local-music");
        register(map, "LOCAL_FILE_NOT_FOUND", "本地音乐文件已不存在，请重新关联文件。", false, "local-music");
        register(map, "LOCAL_FILE_MODIFIED", "本地音乐文件内容或大小已变化，请检查文件。", false, "local-music");
        register(map, "LOCAL_FILE_INVALID", "所选本地文件不是有效的音频文件。", false, "local-music");
        register(map, "LOCAL_FILE_DELETE_FAILED", "删除本地文件失败，请检查权限。", true, "local-music");

        // M7 AI 歌词草稿
        register(map, "AI_FEATURE_DISABLED", "AI 歌词草稿生成功能未启用，请先在设置中主动开启。", false, "ai-lyrics");
        register(map, "AI_PROVIDER_NOT_CONFIGURED", "尚未配置可用的歌词生成模型服务，请先完成配置。", false, "ai-lyrics");
        register(map, "AI_API_KEY_INVALID", "模型服务 API Key 无效或已过期，请检查配置。", false, "ai-lyrics");
        register(map, "AI_QUOTA_EXCEEDED", "模型服务额度已用完，请检查服务额度。", false, "ai-lyrics");
        register(map, "AI_RATE_LIMITED", "模型服务请求过于频繁，请稍后重试。", true, "ai-lyrics");
        register(map, "AI_TIMEOUT", "模型服务响应超时，请检查网络后重试。", true, "ai-lyrics");
        register(map, "AI_NETWORK_ERROR", "无法连接模型服务，请检查网络后重试。", true, "ai-lyrics");
        register(map, "AI_PROVIDER_UNAVAILABLE", "模型服务暂不可用，请稍后重试。", true, "ai-lyrics");
        register(map, "AI_INPUT_INVALID", "创作要求不合法，或包含还原/续写/仿写已有歌曲歌词的请求。", false, "ai-lyrics");
        register(map, "AI_OUTPUT_EMPTY", "模型返回了空内容，未生成草稿，请重试。", true, "ai-lyrics");
        register(map, "AI_OUTPUT_FORMAT_INVALID", "模型返回的内容格式异常，未生成草稿。", true, "ai-lyrics");
        register(map, "AI_GENERATION_FAILED", "歌词草稿生成失败，未保存任何草稿。", true, "ai-lyrics");
        register(map, "AI_DRAFT_SAVE_FAILED", "歌词草稿保存失败，请稍后重试。", true, "ai-lyrics");
        register(map, "AI_DRAFT_NOT_FOUND", "歌词草稿不存在或不属于当前用户。", false, "ai-lyrics");
        register(map, "AI_DRAFT_CONTENT_INVALID", "草稿内容不能为空或过长。", false, "ai-lyrics");
        return map;
    }

    private static void register(Map<String, Definition> map, String code, String message,
                                 boolean retryable, String source) {
        map.put(code, new Definition(true, message, retryable, source));
    }
}
