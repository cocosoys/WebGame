package com.github.cocosoys.mc.webgame.cloud;

/**
 * 默认判定：来源 IP 与会话登记的云机 IP 相同（回环一律不算）。
 *
 * <p>这就是改造前 {@code CloudPlayService.isCloudAddress} 的逻辑，逐字搬过来，
 * 连“空地址不算、回环不算”的顺序都保持一致，确保行为零变化。</p>
 */
public final class IpMatchJoinVerifier implements JoinVerifier {

    @Override
    public String name() {
        return "ip-match";
    }

    @Override
    public boolean verify(JoinContext ctx) {
        if (ctx == null) {
            return false;
        }
        return !ctx.cloudIp.isEmpty()
                && !NetAddress.isLoopback(ctx.sourceIp)
                && NetAddress.sameHost(ctx.cloudIp, ctx.sourceIp);
    }
}
