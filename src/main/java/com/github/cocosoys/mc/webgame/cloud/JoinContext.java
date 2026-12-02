package com.github.cocosoys.mc.webgame.cloud;

/**
 * 一次进服事件的判定上下文。
 *
 * <p>刻意做成扁平的值对象，不引用 {@code CloudPlayService.Session}：判定器只需要
 * “谁、从哪来、该属于哪台云机”，不该顺带拿到会话的全部可变状态。</p>
 */
public final class JoinContext {

    /** 进服的玩家名（审计用；是否作为判据由具体判定器决定）。 */
    public final String playerName;
    /** 本次进服的来源地址（已由调用方归一化前的原始值即可，判定器内部会再归一化）。 */
    public final String sourceIp;
    /** 该会话登记的那台云机地址；空串表示没有可用的云机地址。 */
    public final String cloudIp;
    /** 会话 id，仅用于日志/诊断。 */
    public final String sessionId;

    public JoinContext(String playerName, String sourceIp, String cloudIp, String sessionId) {
        this.playerName = playerName == null ? "" : playerName;
        this.sourceIp = sourceIp == null ? "" : sourceIp;
        this.cloudIp = cloudIp == null ? "" : cloudIp;
        this.sessionId = sessionId == null ? "" : sessionId;
    }
}
