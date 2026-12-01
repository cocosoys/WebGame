package com.github.cocosoys.mc.webgame.shttp;

import com.github.cocosoys.mc.soyshttpovermc.api.SoysHttpOverMcApi;
import com.github.cocosoys.mc.soyshttpovermc.api.WebPageApi;
import com.github.cocosoys.mc.soyshttpovermc.web.WebRegistry;
import com.github.cocosoys.mc.webgame.WebGame;
import com.github.cocosoys.mc.webgame.spring.entity.ClientVersion;
import com.github.cocosoys.mc.webgame.spring.service.WebGameClientService;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 客户端版本页面热登记。
 *
 * <p>每个启用版本登记到 {@code /web/plugins/WebGame/eagler/<id>/}（磁盘目录懒读，
 * 30MB 文件不占堆）；{@code /eagler/} 与 {@code /eagler/index.html} 登记为统一版本选择页。
 * 所有登记条目都打上 {@link #TAG}，变更时 {@code unregisterByTag} 精确撤销后再重建，
 * 不影响 {@link WebGameExpansion} 托管的 dist 页面。</p>
 */
public final class WebGameClientPages {

    private static final Logger LOG = Logger.getLogger(WebGameClientPages.class.getName());

    /** 本类登记条目的专用 tag（与 SoysExpansion 的 dist tag 隔离）。 */
    public static final String TAG = "webgame-client-pages";

    private static final String INDEX_FILE = "index.html";

    private final WebGame plugin;
    private final WebGameClientService clientService;

    private volatile SoysHttpOverMcApi api;

    public WebGameClientPages(WebGame plugin, WebGameClientService clientService) {
        this.plugin = plugin;
        this.clientService = clientService;
    }

    /** 页面扩展注册成功后注入 api（页面扩展未就绪时不发布）。 */
    public void attach(SoysHttpOverMcApi api) {
        this.api = api;
    }

    /** 幂等重建：先撤销本 tag 全部条目，再按当前版本列表重新登记。 */
    public synchronized void publish() {
        SoysHttpOverMcApi a = api;
        if (a == null) {
            return;
        }
        WebPageApi pages = a.getWebPage();
        if (pages == null) {
            return;
        }
        try {
            pages.unregisterByTag(TAG);
        } catch (Throwable t) {
            LOG.log(Level.FINE, "unregister client pages failed: " + t);
        }

        String pagePath = pagePath();
        String rel = pagePath.startsWith("/") ? pagePath.substring(1) : pagePath;
        boolean allowSelect = clientService.allowPlayerSelect();
        String defaultId = clientService.defaultId();
        // 已占用的路径名：所有版本 id 先占位（管理员关闭的版本不能被别名或退役跳转页顶掉）
        Set<String> knownNames = new java.util.HashSet<>();
        for (ClientVersion v : clientService.versions()) {
            knownNames.add(v.getId());
        }
        for (ClientVersion v : clientService.versions()) {
            String id = v.getId();
            String entry = pagePath + id + "/";
            // 存在但不能进的版本（停用 / 文件缺失 / 只允许默认版本）不能"什么都不登记"：
            // SOYS 对未登记的插件路径会回 SPA 外壳，玩家点进去看到的是一个空的后台页面，
            // 比 404 更让人摸不着头脑。这里登记一张说明页，把原因和出口写清楚。
            String blocked = blockedReason(v, allowSelect, defaultId);
            if (blocked != null) {
                String notice = buildNoticePage("该客户端版本当前不可进入",
                        blocked + "\n\nWS 握手同样会被拒绝（服务端会记一条 WARN）。", allowSelect);
                registerPage(pages, entry, notice);
                // 停用版本的别名也要有出口：否则 /eagler/1122/ 这类地址会掉进 SOYS 的
                // SPA 回退，返回一张 200 的空后台页面（实测 10027 B），比 404 更莫名其妙。
                for (String alias : safeAliases(v)) {
                    String name = alias == null ? "" : alias.trim();
                    if (name.isEmpty() || name.indexOf('/') >= 0 || knownNames.contains(name)) {
                        continue;
                    }
                    knownNames.add(name);
                    registerPage(pages, pagePath + name + "/", notice);
                }
                continue;
            }
            if (ClientVersion.isUrl(v.getPath())) {
                // 远程 URL：入口页直接跳转
                registerPage(pages, entry, buildRedirectPage(v.getPath().trim()));
                continue;
            }
            File file = clientService.resolveClientFile(v);
            if (file == null) {
                continue;
            }
            if (INDEX_FILE.equalsIgnoreCase(file.getName())) {
                // index.html：登记父目录，支持相对资源且懒读磁盘
                try {
                    Set<WebRegistry.Entry> entries = pages.registerDirectory(
                            plugin, "/" + rel + id, file.getParentFile());
                    tag(entries);
                } catch (Throwable t) {
                    LOG.log(Level.WARNING, "登记客户端目录失败 " + id + ": " + t);
                }
                try {
                    // 目录登记只覆盖 index.html，不处理 /eagler/<id>/ 尾斜杠；补一个相对跳转页。
                    // 必须用相对地址：页面本身在 /web/plugins/WebGame/eagler/<id>/，
                    // 写 "/eagler/<id>/index.html" 会跳到未登记的根路径。
                    // keepQuery=true：保留 ?user= 等参数，并注入 wg_exit（结束游戏后回选择界面）。
                    byte[] redirect = buildRedirectPage(INDEX_FILE, true)
                            .getBytes(StandardCharsets.UTF_8);
                    tag(java.util.Collections.singleton(
                            pages.registerPage(plugin, entry, redirect, TAG)));
                } catch (Throwable t) {
                    LOG.log(Level.FINE, "登记客户端入口别名失败 " + id + ": " + t);
                }
            } else {
                try {
                    registerPage(pages, entry, new String(
                            Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                } catch (Throwable t) {
                    LOG.log(Level.WARNING, "登记客户端页面失败 " + id + ": " + t);
                }
            }
            // 别名路径（/eagler/1122/ 之类）也必须能进：以前只有 WS 侧认别名，
            // HTTP 侧直接 404，玩家点到的就是一个死链。
            for (String alias : safeAliases(v)) {
                if (alias == null || alias.trim().isEmpty()) {
                    continue;
                }
                String name = alias.trim();
                if (name.indexOf('/') >= 0 || name.equals(id) || knownNames.contains(name)) {
                    continue;
                }
                knownNames.add(name);
                registerPage(pages, pagePath + name + "/", buildRedirectPage(defaultEntry(id)));
            }
        }

        // ===== 退役版本路径 → 当前版本过渡页 =====
        // 书签、旧选择页缓存、别人贴的老链接都会打到 /eagler/1.12.2/ 这种已经不存在的
        // 版本地址。以前它是 404，客户端只能自己 25 秒后报「连接超时」；这里统一登记
        // 成跳转页，把人送回当前版本。
        String landing = landingId(defaultId);
        if (landing != null) {
            int legacy = 0;
            for (String name : legacyPaths()) {
                if (knownNames.contains(name) || INDEX_FILE.equalsIgnoreCase(name)) {
                    continue;
                }
                knownNames.add(name);
                registerPage(pages, pagePath + name + "/", buildRedirectPage(defaultEntry(landing)));
                legacy++;
            }
            if (legacy > 0) {
                LOG.info("已登记 " + legacy + " 条退役版本跳转路径 -> " + defaultEntry(landing));
            }
        }

        String entryHtml = allowSelect ? buildSelectionPage() : buildRedirectPage(defaultEntry(defaultId));
        registerPage(pages, pagePath, entryHtml);
        // 统一入口页的版本统计跟着本页数据一起刷新
        com.github.cocosoys.mc.webgame.shttp.GameHubPages hub = plugin.getGameHubPages();
        if (hub != null) {
            hub.publish();
        }
    }

    /** 登记 {@code <entry>index.html} 与目录别名 {@code <entry>}。 */
    private void registerPage(WebPageApi pages, String entry, String html) {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        try {
            WebRegistry.Entry e = pages.registerPage(plugin, entry + "index.html", bytes, TAG);
            tag(e);
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "登记页面失败 " + entry + ": " + t);
        }
        try {
            WebRegistry.Entry e = pages.registerPage(plugin, entry, bytes, TAG);
            tag(e);
        } catch (Throwable t) {
            // 部分实现对以 "/" 结尾的路径不接受；index.html 已覆盖目录索引
            LOG.log(Level.FINE, "登记目录别名失败 " + entry + ": " + t);
        }
    }

    private String defaultEntry(String defaultId) {
        return com.github.cocosoys.mc.webgame.config.WebGameConfig.WEB_PLUGIN_PREFIX
                + pagePath() + defaultId + "/";
    }

    /**
     * 退役路径该跳到哪个版本：默认版本 → 内置版本 → 第一个可用版本。
     *
     * <p>默认版本被管理员关掉时不能让退役路径指过去，否则又是一个 404。</p>
     */
    private String landingId(String defaultId) {
        if (isUsable(defaultId)) {
            return defaultId;
        }
        String builtin = clientService.builtinId();
        if (isUsable(builtin)) {
            return builtin;
        }
        for (ClientVersion v : clientService.versions()) {
            if (isUsable(v.getId())) {
                return v.getId();
            }
        }
        return null;
    }

    private boolean isUsable(String id) {
        if (id == null || id.trim().isEmpty()) {
            return false;
        }
        try {
            return clientService.isServable(id.trim());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 别名列表（防御式：实体/数据异常不应让整个发布流程中断）。 */
    private List<String> safeAliases(ClientVersion v) {
        try {
            List<String> list = v.getAliases();
            return list == null ? java.util.Collections.emptyList() : list;
        } catch (Throwable t) {
            return java.util.Collections.emptyList();
        }
    }

    /** 退役版本路径列表（config.yml 可覆盖，缺省见 WebGameConfig）。 */
    private List<String> legacyPaths() {
        try {
            com.github.cocosoys.mc.webgame.config.WebGameConfig cfg = plugin.getWebGameConfig();
            if (cfg != null) {
                return cfg.getLegacyVersionPaths();
            }
        } catch (Throwable t) {
            LOG.log(Level.FINE, "读取退役版本路径失败: " + t);
        }
        return java.util.Collections.emptyList();
    }

    /**
     * 该版本为什么不能进；能进则返回 {@code null}。
     *
     * <p>三种原因都要分开写清楚：管理员停用、客户端文件缺失、当前只允许默认版本。
     * 混成一句「不可用」等于让玩家去猜。</p>
     */
    private String blockedReason(ClientVersion v, boolean allowSelect, String defaultId) {
        if (!v.isEnabled()) {
            return "该版本已被管理员停用。";
        }
        if (v.isMissing()) {
            return "该版本的客户端文件缺失（制品包可能被删除或尚未释放）。";
        }
        if (!allowSelect && !v.getId().equals(defaultId)) {
            return "当前只允许进入默认版本，管理员已关闭玩家自选。";
        }
        return null;
    }

    /** 说明页：讲清原因、给出回到选择界面的出口，不自动跳转（避免来回弹）。 */
    private String buildNoticePage(String title, String detail, boolean allowSelect) {
        String back = allowSelect
                ? com.github.cocosoys.mc.webgame.config.WebGameConfig.WEB_PLUGIN_PREFIX + pagePath()
                : defaultEntry(clientService.defaultId());
        String backText = allowSelect ? "返回版本选择" : "进入默认版本";
        return "<!DOCTYPE html>\n"
                + "<html lang=\"zh-CN\">\n<head>\n"
                + "<meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n"
                + "<title>" + escape(title) + "</title>\n"
                + "<style>body{margin:0;min-height:100vh;display:flex;flex-direction:column;align-items:center;"
                + "justify-content:center;background:#0d1220;color:#e8edf7;font-family:-apple-system,"
                + "BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;text-align:center;padding:24px}"
                + "h1{font-size:18px;font-weight:700;margin:0 0 12px}p{font-size:13px;color:#8f9bb3;line-height:1.9;"
                + "white-space:pre-wrap;max-width:520px;margin:0}a{margin-top:20px;display:inline-block;padding:9px 20px;"
                + "border-radius:10px;background:#4f8cff;color:#fff;text-decoration:none;font-size:14px;"
                + "font-weight:600}</style>\n"
                + "</head>\n<body>\n"
                + "<h1>" + escape(title) + "</h1>\n"
                + "<p>" + escape(detail) + "</p>\n"
                + "<a href=\"" + escape(back) + "\">" + escape(backText) + "</a>\n"
                + "</body>\n</html>\n";
    }

    /** 撤销本类登记的全部页面（插件停用时调用）。 */
    public synchronized void unpublish() {
        SoysHttpOverMcApi a = api;
        if (a == null) {
            return;
        }
        try {
            WebPageApi pages = a.getWebPage();
            if (pages != null) {
                pages.unregisterByTag(TAG);
            }
        } catch (Throwable t) {
            LOG.log(Level.FINE, "unpublish client pages failed: " + t);
        }
    }

    // ===== 内部 =====

    private void tag(Set<WebRegistry.Entry> entries) {
        if (entries == null) {
            return;
        }
        for (WebRegistry.Entry e : entries) {
            tag(e);
        }
    }

    private void tag(WebRegistry.Entry entry) {
        if (entry != null && entry.tags != null && !entry.tags.contains(TAG)) {
            entry.tags.add(TAG);
        }
    }

    private String pagePath() {
        String p = plugin.getWebGameConfig() == null ? "/eagler/" : plugin.getWebGameConfig().getPagePath();
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        if (!p.endsWith("/")) {
            p = p + "/";
        }
        return p;
    }

    /**
     * Eagler 选择页：统一入口（/play/）的下一级。
     *
     * <p>顶栏品牌 + 返回统一入口；默认版本置顶带「默认」徽标，其余按管理员拖拽顺序。
     * 视觉全部走 {@link com.github.cocosoys.mc.webgame.shttp.GamePageTheme}，
     * 与 /play/、/cloud/ 同款。</p>
     */
    private String buildSelectionPage() {
        String pagePath = pagePath();
        String prefix = com.github.cocosoys.mc.webgame.config.WebGameConfig.WEB_PLUGIN_PREFIX;
        String defaultId = clientService.defaultId();

        // 默认版本强制置顶，其余按管理员拖拽顺序
        List<ClientVersion> ordered = new ArrayList<>();
        ClientVersion defaultVersion = null;
        for (ClientVersion v : clientService.versions()) {
            if (!v.isEnabled() || v.isMissing()) {
                continue;
            }
            if (v.getId().equals(defaultId)) {
                defaultVersion = v;
            } else {
                ordered.add(v);
            }
        }
        if (defaultVersion != null) {
            ordered.add(0, defaultVersion);
        }

        StringBuilder cards = new StringBuilder(1024);
        int count = 0;
        for (ClientVersion v : ordered) {
            count++;
            String name = escape(v.getName());
            String mc = escape(v.getMcVersionText());
            boolean isDefault = v.getId().equals(defaultId);
            String back = prefix + pagePath + v.getId() + "/" + INDEX_FILE;
            String gate = prefix + PlayerNamePage.PATH + "?kind=eagler&label=" + urlEncode(v.getName())
                    + "&back=" + urlEncode(back);
            cards.append("<a class=\"card").append(isDefault ? " card-default" : "")
                    .append("\" href=\"").append(escape(gate)).append("\">")
                    .append("<div class=\"card-head\"><span class=\"card-name\">").append(name).append("</span>");
            if (isDefault) {
                cards.append("<span class=\"badge\">默认</span>");
            }
            cards.append("</div><div class=\"card-meta\">");
            if (!mc.isEmpty()) {
                cards.append("<span>MC ").append(mc).append("</span>");
            }
            if (!v.getAliases().isEmpty()) {
                cards.append("<span>别名 ").append(escape(String.join(" / ", v.getAliases()))).append("</span>");
            }
            if (v.getSource() != null && ClientVersion.SOURCE_BUILTIN.equals(v.getSource())) {
                cards.append("<span>内置</span>");
            }
            cards.append("</div></a>");
        }
        if (count == 0) {
            cards.append("<div class=\"empty\">暂无可用的客户端版本，请联系管理员。</div>");
        }

        StringBuilder body = new StringBuilder(1024);
        body.append(com.github.cocosoys.mc.webgame.shttp.GamePageTheme
                .topbar(com.github.cocosoys.mc.webgame.shttp.GameHubPages.PLAY_URL))
                .append("<h1>Eagler 网页版</h1>\n")
                .append("<p class=\"sub\">浏览器直连服务器，不需要云主机、也不用安装客户端。选择一个版本开始游戏。</p>\n")
                .append("<img class=\"banner\" src=\"")
                .append(com.github.cocosoys.mc.webgame.shttp.GamePageTheme.image("eagler.jpg"))
                .append("\" alt=\"\">\n")
                .append("<div class=\"sec\">客户端版本 · ").append(count).append(" 个</div>\n")
                .append("<div class=\"grid\">").append(cards).append("</div>\n")
                .append(com.github.cocosoys.mc.webgame.shttp.GamePageTheme
                        .foot("WebGame · Eagler 网页版"));

        return com.github.cocosoys.mc.webgame.shttp.GamePageTheme
                .shell("Eagler 网页版 · 选择版本", "", body.toString());
    }

    /**
     * 跳转页：{@code /eagler/} 的严格模式入口与远程 URL 客户端共用。
     *
     * <p>不能把客户端 HTML 直接挂到 {@code /eagler/}：内置客户端的 WS 地址是
     * {@code /eagler}，会被网关按子路径归属成内置版本。</p>
     *
     * @param target 完整跳转地址（可为绝对 URL 或站内路径）
     */
    private String buildRedirectPage(String target) {
        return buildRedirectPage(target, false);
    }

    /**
     * 跳转页。
     *
     * @param target     完整跳转地址（可为绝对 URL 或站内路径）
     * @param keepQuery  是否保留当前 query 并追加 {@code wg_exit=<选择界面地址>}：
     *                   客户端进入游戏时读 {@code ?user=} 等参数，老实现直接
     *                   {@code location.replace("index.html")} 会把参数丢掉，导致
     *                   名称页 ↔ 入口页死循环；顺带把“结束游戏后回哪里”注入给客户端脚本。
     */
    private String buildRedirectPage(String target, boolean keepQuery) {
        String href = escape(target);
        String meta = keepQuery ? "" :
                "<meta http-equiv=\"refresh\" content=\"0;url=" + href + "\">\n";
        String script;
        if (keepQuery) {
            String exit = GameHubPages.PLAY_URL;
            script = "<script>(function(){var q;try{q=new URLSearchParams(location.search||\"\");}"
                    + "catch(e){q=new URLSearchParams(\"\");}"
                    + "q.set(\"wg_exit\"," + js(exit) + ");"
                    + "location.replace(" + js(target) + "+\"?\"+q.toString()+(location.hash||\"\"));})();</script>\n";
        } else {
            script = "<script>location.replace(" + js(target) + ");</script>\n";
        }
        return "<!DOCTYPE html>\n"
                + "<html lang=\"zh-CN\">\n<head>\n"
                + "<meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n"
                + meta
                + "<title>正在进入游戏</title>\n"
                + script
                + "<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;"
                + "background:#0d1220;color:#8f9bb3;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC',"
                + "'Microsoft YaHei',sans-serif;font-size:14px}a{color:#4f8cff}</style>\n"
                + "</head>\n<body>\n"
                + "<p>正在进入游戏，若未自动跳转请<a href=\"" + href + "\">点击此处</a>。</p>\n"
                + "</body>\n</html>\n";
    }

    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    /** JS 字符串字面量（仅用于内联跳转，路径不含引号/反斜杠）。 */
    private static String js(String s) {
        if (s == null) {
            return "\"\"";
        }
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** URL 查询参数编码（UTF-8）。 */
    private static String urlEncode(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }
}
