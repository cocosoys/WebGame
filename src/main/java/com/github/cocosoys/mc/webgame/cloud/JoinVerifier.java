package com.github.cocosoys.mc.webgame.cloud;

/**
 * 进服判定器：回答“这次进服是不是我们刚启动的那台云机发起的”。
 *
 * <p>抽出来的理由不是代码整洁，而是<b>这条判据在商业环境里一定会换</b>：
 * 内网里云机有固定 IP，可以直接比来源；公网/容器环境里来源是 NAT 出口，IP 不再等于身份。
 * 把判据收进接口后，未来换票据、换名字窗口、换出口白名单都不需要动会话服务。</p>
 */
public interface JoinVerifier {

    /** 实现名，只用于日志。 */
    String name();

    /**
     * @return true 表示这次进服来自该会话的云机，可以记为“已进服”。
     */
    boolean verify(JoinContext ctx);
}
