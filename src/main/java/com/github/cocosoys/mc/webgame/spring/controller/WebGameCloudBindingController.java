package com.github.cocosoys.mc.webgame.spring.controller;

import com.github.cocosoys.mc.soyshttpovermc.annotations.Anonymous;
import com.github.cocosoys.mc.soyshttpovermc.annotations.ApiName;
import com.github.cocosoys.mc.soyshttpovermc.annotations.ApiPublic;
import com.github.cocosoys.mc.soyshttpovermc.annotations.GetMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.PostMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestBody;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestMapping;
import com.github.cocosoys.mc.soyshttpovermc.annotations.RequestParam;
import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.soyshttpovermc.web.ApiRequestContext;
import com.github.cocosoys.mc.webgame.spring.service.CloudBindingService;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 云机绑定端点：{@code POST /cloud/bind}、{@code POST /cloud/unbind}、{@code GET /cloud/profile}。
 *
 * <p>与 {@code cloud-stream} 的 {@code binding.rs} 一对一。三条都必须匿名可达：调用方是
 * 云机进程，没有 SOYS 登录态。安全边界靠地址与口令，不靠登录：</p>
 * <ul>
 *   <li>{@code bind} 第一次是 TOFU（地址此前没有记录才接受），之后同地址换机器一律 409；</li>
 *   <li>{@code profile} 必须带与记录一致的 {@code X-Cloud-Key}，否则 401 —— 这是唯一
 *       会往下发配置的端点，也是唯一需要真正鉴权的端点；</li>
 *   <li>{@code unbind} 用机器名对齐，避免"知道地址就能把别人踢下线"。</li>
 * </ul>
 */
@Anonymous
@ApiPublic
@RequestMapping("/cloud")
public class WebGameCloudBindingController {

    private static final String HEADER_CLOUD_KEY = "X-Cloud-Key";

    private final CloudBindingService bindingService;

    public WebGameCloudBindingController(CloudBindingService bindingService) {
        this.bindingService = bindingService;
    }

    @ApiName("云机绑定登记")
    @PostMapping("/bind")
    public AjaxResult bind(@RequestBody Map<String, Object> body) {
        return bindingService.bind(body == null ? new LinkedHashMap<>() : body);
    }

    @ApiName("云机解绑通知")
    @PostMapping("/unbind")
    public AjaxResult unbind(@RequestBody Map<String, Object> body) {
        return bindingService.unbind(body == null ? new LinkedHashMap<>() : body);
    }

    @ApiName("云机配置下发")
    @GetMapping("/profile")
    public AjaxResult profile(@RequestParam(name = "address", required = false) String address) {
        return bindingService.profile(address, headerCloudKey());
    }

    private String headerCloudKey() {
        ApiRequestContext ctx = ApiRequestContext.current();
        if (ctx == null) {
            return "";
        }
        Map<String, String> headers = ctx.getHeaders();
        if (headers == null || headers.isEmpty()) {
            return "";
        }
        String direct = headers.get(HEADER_CLOUD_KEY);
        if (direct != null) {
            return direct.trim();
        }
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && HEADER_CLOUD_KEY.equalsIgnoreCase(e.getKey().trim())) {
                return e.getValue() == null ? "" : e.getValue().trim();
            }
        }
        return "";
    }
}
