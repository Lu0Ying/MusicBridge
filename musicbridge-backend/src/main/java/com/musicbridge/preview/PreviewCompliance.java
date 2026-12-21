package com.musicbridge.preview;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 试听合规能力的服务端判定（Apple Promo Content 条件逐条核对）。
 * <p>把"能不能提供试听"做成可配置开关 + 可查询的阻塞条目，而不是在文档里声明一句免责。
 * 只要开关没打开，{@code /preview} 一律返回 {@code available=false, reason=TERMS_UNVERIFIED}，
 * 并把未满足的条目写进 {@code detail}；元数据与封面不受影响。</p>
 * <p>逐条结论（对照 https://performance-partners.apple.com/search-api）：</p>
 * <ol>
 *   <li>仅用于推广对应 Apple 商店内容 —— 产品内只播放当前识别歌曲，满足；</li>
 *   <li>提供 Apple 商店页面链接 —— 契约 §3.3 已下发 {@code metadata.storePageUrl}（iTunes {@code trackViewUrl}），
 *   桌面端商店页入口优先打开该精确曲目页；但 {@code blockingConditions()} 里的 {@code STORE_PAGE_LINK_MISSING}
 *   本批**未移除**，因为合规判定整体仍由 {@code terms-verified} 关闭，条目增删需要单独确认；</li>
 *   <li>按需展示 Apple 商店徽章 —— 桌面端未实现，<b>不满足</b>；</li>
 *   <li>展示 "provided courtesy of iTunes" —— 桌面端未实现，<b>不满足</b>；</li>
 *   <li>仅以流式方式使用 —— 后端只做代理转发，满足；</li>
 *   <li>不得下载/保存/缓存音频 —— 后端不落盘、不缓存音频字节并声明 {@code no-store}，满足（桌面端需同样保证）；</li>
 *   <li>不得与视频同步 —— 产品无视频功能，满足；</li>
 *   <li>不得作为独立娱乐内容使用 —— 当前形态为"识曲结果的试听入口"，是否算独立娱乐用途需要业务侧确认，<b>未确认</b>。</li>
 * </ol>
 */
@Component
public class PreviewCompliance {

    /** 不可变：只允许流式，不允许下载 */
    public static final String LICENSE = "STREAMING_PREVIEW_ONLY";

    private final PreviewProperties properties;

    public PreviewCompliance(PreviewProperties properties) {
        this.properties = properties;
    }

    /** 未显式确认合规前一律不允许对外提供试听 */
    public boolean streamingAllowed() {
        return properties.isTermsVerified();
    }

    /** 未满足的条款编号与原因，按 Apple 条件顺序给出，便于汇报时逐条说明卡在哪里 */
    public List<String> blockingConditions() {
        return List.of(
                "STORE_PAGE_LINK_MISSING",
                "STORE_BADGE_NOT_IMPLEMENTED",
                "COURTESY_NOTICE_NOT_IMPLEMENTED",
                "INDEPENDENT_ENTERTAINMENT_UNCONFIRMED");
    }

    public String unverifiedDetail() {
        return "未确认满足 Apple Promo Content 条件：" + String.join(",", blockingConditions());
    }
}
