package com.github.cocosoys.mc.webgame.cloud;

/**
 * 控制面传输：把“对会话代理说什么”和“怎么到达它”分开。
 *
 * <p>现在的实现是 HTTP 直连（{@link HttpControlTransport}）。将来设备在 NAT 后面、
 * 只能走域名代理或由设备主动连回控制面时，换一个实现即可，会话服务不用改。</p>
 *
 * <p>所有方法都返回原始响应体；状态码语义由调用方按现有约定解析，保持行为不变。</p>
 */
public interface ControlTransport {

    /** {@code POST /session/prepare}。 */
    String prepare(DeviceEndpoint endpoint, String key, String body, long timeoutMs) throws Exception;

    /** {@code POST /session/end}。 */
    String end(DeviceEndpoint endpoint, String key, long timeoutMs) throws Exception;

    /** {@code GET /session/status}。 */
    String status(DeviceEndpoint endpoint, String key, long timeoutMs) throws Exception;

    /** 任意代理端点（{@code /health}、{@code /client/verify}、{@code /client/redeploy} 等）。 */
    String request(DeviceEndpoint endpoint, String pathAndQuery, String method, String body,
                   String key, long timeoutMs) throws Exception;
}
