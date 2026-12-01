
    // ===== WebGame auto-join bootstrap v6 (standalone .js, defer-loaded) =====
    // v6 变化：遮罩不再"25 秒硬报连接超时"，改为按真实 WS/握手阶段显示状态，
    // 失败时给出服务端真正的原因；90 秒仍无连接才提示"仍未连上"并给重试（带 wgr 破缓存）。
    (function () {
        "use strict";
        var NS = "_eaglercraft_1.12";
        var PENDING_KEY = "wg_auto_pending";
        var LAST_KEY = "wg_auto_last";

        // ===== 阶段计时 / 日志 =====
        // 一律用 performance.now（单调时钟），便于和控制台时间轴对齐。
        var W0 = (window.performance && window.performance.now)
            ? window.performance.now() : Date.now();
        function wgNow() {
            return (window.performance && window.performance.now)
                ? window.performance.now() : Date.now();
        }
        function wgSec() { return (wgNow() - W0) / 1000; }
        function wgSecText(s) { return (Math.round(s * 10) / 10).toFixed(1); }
        function wgLog(msg) {
            try { console.info("[WebGame] " + wgSecText(wgSec()) + "s " + msg); } catch (e) {}
        }
        // 共享状态：WS 包装器写，遮罩读，两边都不依赖彼此的闭包
        var WG = {
            phase: "boot",   // boot | ws | open | login | fail
            detail: "",
            wsUrl: "",
            openAt: 0,
            frameAt: 0,
            lastError: "",
            closed: 0,
            hidden: false
        };
        wgLog("bootstrap v6 ready, href=" + location.pathname + (location.search || ""));

        // ===== 游戏结束 → 回选择界面 =====
        // 判定规则（只认服务端/客户端明确的“结束”，连接失败一律留在本页，便于排查）：
        //   1) 服务端在 PLAY 阶段断开时下发 close reason "WG_END ..." → 结束，回 /play/；
        //   2) 玩家在游戏内主动断开（客户端自己 close，无 reason）→ 结束，回 /play/；
        //   3) 其余（证书/握手/被拒/断网，服务端 reason 为 "WG_FAIL ..." 或根本没连上）
        //      → 只显示错误遮罩，不跳转。
        var EXIT_URL = (function () {
            try {
                var q = new URLSearchParams(location.search || "");
                var x = q.get("wg_exit");
                if (x) return x;
            } catch (e) {}
            var p = location.pathname || "";
            var i = p.indexOf("/eagler/");
            var base = i >= 0 ? p.substring(0, i) : "";
            if (!base) return "/web/plugins/WebGame/play/";
            return base + "/play/";
        })();
        var leaving = false;
        window.addEventListener("pagehide", function () { leaving = true; });
        window.addEventListener("beforeunload", function () { leaving = true; });

        /** 重新载入本页并强制绕开缓存（wgr= 时间戳）。 */
        function wgRetry() {
            try {
                var u = new URL(location.href);
                u.searchParams.set("wgr", String(Date.now()));
                wgLog("retry -> " + u.toString());
                location.replace(u.toString());
            } catch (e) {
                try { location.reload(); } catch (e2) {}
            }
        }

        function endOverlay(title, detail, withRetry) {
            try {
                WG.hidden = true;
                var boot = document.getElementById("wg_overlay");
                if (boot && boot.parentNode) boot.parentNode.removeChild(boot);
                var old = document.getElementById("wg_end_overlay");
                if (old && old.parentNode) old.parentNode.removeChild(old);
                var ov = document.createElement("div");
                ov.id = "wg_end_overlay";
                ov.style.cssText = "position:fixed;inset:0;z-index:2147483647;background:#070b16;"
                    + "display:flex;flex-direction:column;align-items:center;justify-content:center;"
                    + "font-family:'Microsoft YaHei','PingFang SC',Arial,sans-serif;color:#e8edf7;text-align:center;"
                    + "padding:24px;box-sizing:border-box;cursor:default";
                var t = document.createElement("div");
                t.style.cssText = "font-size:20px;font-weight:700;letter-spacing:.02em";
                t.textContent = title || "游戏已结束";
                var d = document.createElement("div");
                d.style.cssText = "margin-top:10px;font-size:13px;color:#8f9bb3;line-height:1.8;max-width:560px;"
                    + "white-space:pre-wrap;word-break:break-word";
                d.textContent = detail || "";
                ov.appendChild(t);
                ov.appendChild(d);
                if (withRetry) {
                    var b = document.createElement("button");
                    b.type = "button";
                    b.textContent = "重新连接";
                    b.style.cssText = "margin-top:20px;padding:10px 22px;border-radius:10px;border:1px solid rgba(255,255,255,.18);"
                        + "background:#4f8cff;color:#fff;font-size:14px;font-weight:600;cursor:pointer";
                    b.onclick = function () { wgRetry(); };
                    ov.appendChild(b);
                }
                (document.body || document.documentElement).appendChild(ov);
            } catch (e) {}
        }

        function goHub(reason, delay) {
            if (leaving) return;
            endOverlay("游戏已结束", reason ? (reason + "\n\n正在返回选择界面…") : "正在返回选择界面…", false);
            leaving = true;
            setTimeout(function () {
                try { location.replace(EXIT_URL); } catch (e) { location.href = EXIT_URL; }
            }, delay || 1500);
        }

        /** 把一次 WS 关闭翻译成人话（区分"结束"与"失败"）。 */
        function describeClose(code, reason) {
            var text = (reason || "").replace(/^WG_(END|FAIL)\s*/, "");
            var base = "错误码 " + code + (reason ? ("：" + reason) : "");
            if (code === 1006) {
                base += "\n1006 表示连接在握手阶段就被断开：证书不受信任、被代理/防火墙拦截、"
                    + "或服务端未接管该版本的 WebSocket（服务端日志会有一条 WARN）。";
            } else if (code === 1011) {
                base += "\n1011 是服务端主动拒绝，具体原因见上面的文字。";
            }
            return text ? (text + "\n\n(" + base + ")") : base;
        }

        (function () {
            var OrigWS = window.WebSocket;
            if (!OrigWS) return;
            function Wrapper(url, protocols) {
                var ws = (protocols === undefined) ? new OrigWS(url) : new OrigWS(url, protocols);
                try {
                    if (typeof url === "string" && url.indexOf("/eagler") >= 0) {
                        var opened = false, sawData = false;
                        WG.wsUrl = url;
                        WG.phase = "ws";
                        wgLog("ws connect " + url);
                        ws.addEventListener("open", function () {
                            opened = true;
                            WG.phase = "open";
                            WG.openAt = wgSec();
                            wgLog("ws open @" + wgSecText(WG.openAt) + "s -> " + url);
                            // 不再在 open 瞬间揭遮罩：握手/登录还在进行，遮罩继续显示真实阶段。
                        });
                        ws.addEventListener("message", function (ev) {
                            if (ev && typeof ev.data !== "string") {
                                if (!sawData) {
                                    sawData = true;
                                    WG.frameAt = wgSec();
                                    WG.phase = "login";
                                    wgLog("first server frame @" + wgSecText(WG.frameAt) + "s（握手已开始）");
                                    // 收到服务器数据说明客户端已经进入登录流程，此时让客户端自己画界面
                                    setTimeout(function () {
                                        if (window.__wgHideOverlay) window.__wgHideOverlay();
                                    }, 1200);
                                }
                            }
                        });
                        ws.addEventListener("error", function () {
                            WG.lastError = "WebSocket error（证书不受信任 / 被代理拦截 / 服务端未接管该路径）";
                            wgLog("ws error @" + wgSecText(wgSec()) + "s " + WG.lastError);
                        });
                        ws.addEventListener("close", function (ev) {
                            if (leaving) return;
                            var code = ev && typeof ev.code === "number" ? ev.code : 0;
                            var reason = (ev && ev.reason) || "";
                            var text = (reason || "").replace(/^WG_(END|FAIL)\s*/, "");
                            WG.closed++;
                            wgLog("ws close @" + wgSecText(wgSec()) + "s code=" + code
                                + " reason=" + reason + " opened=" + opened + " data=" + sawData);
                            if (reason.indexOf("WG_END") === 0) {
                                goHub(text || "你已离开服务器", 1600);
                                return;
                            }
                            if (reason.indexOf("WG_FAIL") === 0) {
                                WG.phase = "fail";
                                endOverlay("连接失败", (text || "服务器拒绝了本次连接")
                                    + "\n\n（如持续失败请按 F12 查看控制台日志）", true);
                                return;
                            }
                            // 无 reason：玩家在游戏内点了“断开连接”，客户端主动关闭 → 视为结束
                            if (opened && sawData && (code === 1000 || code === 1005 || code === 1006)) {
                                goHub("你已离开服务器", 900);
                                return;
                            }
                            // 连都没连上就关了：把真实原因摆出来，而不是让客户端自己报“握手超时”
                            WG.phase = "fail";
                            var head = opened ? "连接失败" : "无法建立连接";
                            var detail = describeClose(code, reason)
                                + (WG.wsUrl ? ("\n\n目标：" + WG.wsUrl) : "")
                                + "\n已尝试 " + wgSecText(wgSec()) + " 秒"
                                + "\n\n（如持续失败请按 F12 查看控制台日志）";
                            endOverlay(head, detail, true);
                        });
                    }
                } catch (e) {}
                return ws;
            }
            Wrapper.prototype = OrigWS.prototype;
            Wrapper.CONNECTING = OrigWS.CONNECTING;
            Wrapper.OPEN = OrigWS.OPEN;
            Wrapper.CLOSING = OrigWS.CLOSING;
            Wrapper.CLOSED = OrigWS.CLOSED;
            try { window.WebSocket = Wrapper; } catch (e) {}
        })();
        function nbtString(s) {
            var bytes = new TextEncoder().encode(s);
            var out = new Uint8Array(bytes.length + 2);
            new DataView(out.buffer).setUint16(0, s.length);
            out.set(bytes, 2);
            return out;
        }
        function intBE(v) { var b = new ArrayBuffer(4); new DataView(b).setInt32(0, v); return new Uint8Array(b); }
        function nbtName(tag, name, payload) {
            var nb = new TextEncoder().encode(name);
            var out = new Uint8Array(1 + nb.length + 2 + payload.length);
            out[0] = tag;
            new DataView(out.buffer).setUint16(1, name.length);
            out.set(nb, 3);
            out.set(payload, 3 + nb.length);
            return out;
        }
        function concatBytes(a, b) {
            var out = new Uint8Array(a.length + b.length);
            out.set(a, 0); out.set(b, a.length);
            return out;
        }
        function buildProfile(u) {
            var parts = [
                new Uint8Array([10, 0, 0]),
                nbtName(9, "capes", concatBytes(new Uint8Array([0]), intBE(0))),
                nbtName(3, "presetCape", intBE(0)),
                nbtName(3, "customCape", intBE(-1)),
                nbtName(9, "skins", concatBytes(new Uint8Array([0]), intBE(0))),
                nbtName(8, "username", nbtString(u)),
                nbtName(3, "presetSkin", intBE(0)),
                nbtName(3, "customSkin", intBE(-1)),
                new Uint8Array([0])
            ];
            var len = 0, i;
            for (i = 0; i < parts.length; i++) len += parts[i].length;
            var out = new Uint8Array(len), o = 0;
            for (i = 0; i < parts.length; i++) { out.set(parts[i], o); o += parts[i].length; }
            return out;
        }
        function toB64(bytes) {
            var bin = "";
            for (var i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
            return btoa(bin);
        }
        function cleanName(s) {
            return (s || "").replace(/[^A-Za-z0-9_\u4e00-\u9fa5]/g, "").substring(0, 16);
        }
        function applyProfile(u) {
            return (async function () {
                var raw = buildProfile(u);
                var cs = new CompressionStream("gzip");
                var buf = await new Response(new Blob([raw]).stream().pipeThrough(cs)).arrayBuffer();
                localStorage.setItem(NS + ".p", toB64(new Uint8Array(buf)));
                localStorage.setItem(LAST_KEY, u);
                localStorage.setItem(PENDING_KEY, u);
            })();
        }
        var pending = localStorage.getItem(PENDING_KEY);
        var params = new URLSearchParams(window.location.search);
        var urlUser = cleanName(params.get("user") || "");
        if (pending && urlUser && cleanName(pending) !== urlUser) {
            localStorage.removeItem(PENDING_KEY);
            pending = null;
        }
        if (!pending) {
            if (urlUser && urlUser.length >= 3) {
                applyProfile(urlUser).then(function () { window.location.reload(); });
                return;
            }
            // 客户端内不再自己弹用户名框：没有名字就去统一名称页，填完再带 ?user= 回来。
            var back = window.location.pathname || "";
            window.location.replace("/web/plugins/WebGame/play/name/?kind=eagler&label="
                + encodeURIComponent(document.title || "Eagler 网页版")
                + "&back=" + encodeURIComponent(back));
            return;
        }
        var username = pending;
        (function () {
            // ===== 阶段化遮罩 =====
            // 只陈述"现在到哪一步了 + 已用多久"，不做倒计时判死：客户端从冷缓存到真正
            // 建立 WS 需要下载/初始化 1.12.2，实测可达 25 秒以上，任何固定阈值都会误报。
            var SLOW_SEC = 90;
            var PHASES = {
                boot: ["正在启动客户端", "正在加载 1.12.2 客户端（首次约 16–31 MB，之后走浏览器缓存）"],
                ws: ["正在连接服务器", "已发起 WebSocket 连接，等待服务器响应…"],
                open: ["正在与服务器握手", "WebSocket 已建立，正在完成加密握手…"],
                login: ["正在登录服务器", "已收到服务器数据，正在完成登录…"],
                fail: ["连接失败", ""]
            };

            function phaseInfo() {
                var p = PHASES[WG.phase] || PHASES.boot;
                var title = p[0];
                var detail = p[1];
                if (WG.phase === "fail") {
                    detail = WG.detail || "连接已断开。";
                }
                return { title: title, detail: detail };
            }

            function buildOverlay2() {
                if (WG.hidden) return;
                if (document.getElementById("wg_overlay")) return;
                var ov = document.createElement("div");
                ov.id = "wg_overlay";
                ov.style.cssText = "position:fixed;top:0;left:0;width:100%;height:100%;z-index:99999;"
                    + "background:#070b16;display:flex;flex-direction:column;align-items:center;justify-content:center;"
                    + "font-family:'Microsoft YaHei','PingFang SC',Arial,sans-serif;text-align:center;padding:24px;"
                    + "box-sizing:border-box;color:#e8edf7";
                ov.innerHTML = ""
                    + "<div id='wg_title' style='font-size:20px;font-weight:700'>正在启动客户端</div>"
                    + "<div id='wg_detail' style='color:#8f9bb3;font-size:13px;margin-top:10px;line-height:1.8;"
                    + "max-width:560px;white-space:pre-wrap;word-break:break-word'>正在加载客户端…</div>"
                    + "<div id='wg_elapsed' style='color:#5c677d;font-size:12px;margin-top:14px'>已用 0.0 秒</div>"
                    + "<div id='wg_extra' style='color:#5c677d;font-size:12px;margin-top:8px;"
                    + "max-width:560px;white-space:pre-wrap;word-break:break-word'></div>"
                    + "<div id='wg_user' style='color:#5c677d;font-size:12px;margin-top:6px'>用户名：" + username + "</div>";
                document.body.appendChild(ov);
                render();
            }

            function render() {
                if (WG.hidden) return;
                var ov = document.getElementById("wg_overlay");
                if (!ov) return;
                var info = phaseInfo();
                var t = document.getElementById("wg_title");
                var d = document.getElementById("wg_detail");
                var e = document.getElementById("wg_elapsed");
                var x = document.getElementById("wg_extra");
                var elapsed = wgSec();
                if (t) t.textContent = info.title;
                if (d) d.textContent = info.detail;
                if (e) {
                    var stage = WG.phase === "boot" ? "客户端加载"
                        : WG.phase === "ws" ? "等待服务器响应"
                        : WG.phase === "open" ? "握手中"
                        : WG.phase === "login" ? "登录中" : "已中断";
                    e.textContent = "已用 " + wgSecText(elapsed) + " 秒 · " + stage;
                }
                if (x) {
                    var extra = "";
                    if (WG.phase !== "fail" && elapsed >= SLOW_SEC) {
                        extra = "已经等待超过 " + SLOW_SEC + " 秒仍未建立连接。\n"
                            + "常见原因：证书不受信任、代理/防火墙拦截、服务器尚未就绪。\n"
                            + "按 F12 看控制台，或点下方按钮重试。";
                    } else if (WG.phase === "fail" && WG.lastError) {
                        extra = WG.lastError;
                    }
                    x.textContent = extra;
                }
                var btn = document.getElementById("wg_retry");
                var need = WG.phase === "fail" || elapsed >= SLOW_SEC;
                if (need && !btn) {
                    btn = document.createElement("button");
                    btn.id = "wg_retry";
                    btn.type = "button";
                    btn.textContent = "重新连接";
                    btn.style.cssText = "margin-top:18px;padding:10px 22px;border-radius:10px;"
                        + "border:1px solid rgba(255,255,255,.18);background:#4f8cff;color:#fff;"
                        + "font-size:14px;font-weight:600;cursor:pointer";
                    btn.onclick = function () { wgRetry(); };
                    ov.appendChild(btn);
                } else if (!need && btn && btn.parentNode) {
                    btn.parentNode.removeChild(btn);
                }
            }

            function guardOverlay2() {
                if (document.body) { buildOverlay2(); }
                else { var wt = setInterval(function () { if (document.body) { clearInterval(wt); buildOverlay2(); } }, 50); }
                try {
                    if (window.MutationObserver) {
                        var mo = new MutationObserver(function () { buildOverlay2(); });
                        mo.observe(document.documentElement, { childList: true, subtree: true });
                    }
                } catch (e) {}
                setInterval(buildOverlay2, 1000);
            }
            guardOverlay2();
            // 250ms 刷新一次状态（文案只在阶段变化时才真正改变，成本可忽略）
            setInterval(render, 250);
            // 只做「提示」，不做判死：30/60/90 秒各留一条时间轴，方便事后对照日志。
            [30000, 60000, 90000].forEach(function (ms) {
                setTimeout(function () {
                    if (WG.hidden) return;
                    wgLog("still " + WG.phase + " after " + (ms / 1000) + "s"
                        + (WG.wsUrl ? (" url=" + WG.wsUrl) : " 尚未发起 WebSocket"));
                }, ms);
            });
            window.__wgHideOverlay = function () {
                WG.hidden = true;
                wgLog("overlay hidden @" + wgSecText(wgSec()) + "s (phase=" + WG.phase + ")");
                var o = document.getElementById("wg_overlay");
                if (o) { o.style.display = "none"; if (o.parentNode) o.parentNode.removeChild(o); }
            };
        // 只做两次安全按键：第一次通过“按任意键开启声音”，第二次在服务器列表
        // 出现后确认进入默认服务器。绝不再按 ArrowDown —— 服务器列表为空时那会越界崩溃。
        (function () {
            function getCanvas() {
                var f = document.getElementById("game_frame");
                return f ? f.querySelector("canvas") : null;
            }
            function tapEnter() {
                var c = getCanvas();
                if (!c) return;
                ["keydown", "keyup"].forEach(function (type) {
                    c.dispatchEvent(new KeyboardEvent(type, {
                        bubbles: true, cancelable: true, code: "Enter", key: "Enter",
                        keyCode: 13, which: 13
                    }));
                });
            }
            function brightness() {
                var c = getCanvas();
                if (!c) return null;
                try {
                    var tmp = document.createElement("canvas");
                    tmp.width = 16; tmp.height = 16;
                    var t = tmp.getContext("2d");
                    t.drawImage(c, 0, 0, 16, 16);
                    var d = t.getImageData(0, 0, 16, 16).data;
                    var sum = 0;
                    for (var i = 0; i < d.length; i += 4) sum += (d[i] + d[i + 1] + d[i + 2]) / 3;
                    return sum / (d.length / 4);
                } catch (e) { return null; }
            }
            var canvasAt = 0, soundAt = 0, entryAt = 0, brightHits = 0;
            var timer = setInterval(function () {
                if (entryAt) { clearInterval(timer); return; }
                if (!getCanvas()) return;
                if (!canvasAt) {
                    canvasAt = Date.now();
                    wgLog("canvas ready @" + wgSecText(wgSec()) + "s");
                }
                if (!soundAt) {
                    if (Date.now() - canvasAt >= 6000) {
                        tapEnter();
                        soundAt = Date.now();
                        wgLog("tap enter #1 (sound unlock)");
                    }
                    return;
                }
                if (Date.now() - soundAt < 3500) return;
                var b = brightness();
                if (b !== null && b > 25) brightHits++; else brightHits = 0;
                if (brightHits >= 3) {
                    tapEnter();
                    entryAt = Date.now();
                    wgLog("tap enter #2 (join default server) @" + wgSecText(wgSec()) + "s");
                    clearInterval(timer);
                } else if (Date.now() - soundAt > 15000) {
                    clearInterval(timer);
                }
            }, 500);
        })();
        })();
    })();
    
