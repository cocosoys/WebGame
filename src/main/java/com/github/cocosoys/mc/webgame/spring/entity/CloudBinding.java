package com.github.cocosoys.mc.webgame.spring.entity;

import com.dlz.db.annotation.IdType;
import com.dlz.db.annotation.TableId;
import com.dlz.db.annotation.TableName;

/**
 * 一条云机绑定关系：<b>地址即主键</b>。
 *
 * <p>为什么键是地址而不是设备 id：云机在 E2B 这类平台后面会重建，机器名会变、
 * 沙箱 id 更会变，唯一稳定的是"运维手填的那个 {@code http://host:port}"。
 * 用 id 做主键的话，沙箱一重建就会多出一条"另一台机器"，而旧记录永远挂在台账上。</p>
 *
 * <p>两态：无记录 = 未绑定；有记录 = 绑定中（没有 TTL，也没有 pending ——
 * 绑上就一直绑着，直到云机自己解约或管理员在 ERP 里强拆）。</p>
 *
 * <p>{@code token} 是绑定时云机自己生成、随后回调送过来的口令。它<b>只</b>用于
 * {@code /cloud/profile} 的 {@code X-Cloud-Key} 校验，以及心跳上报的同一把钥匙；
 * ERP 列表里永远只显示掩码。</p>
 */
@TableName("cloud-bindings")
public class CloudBinding {

    public static final String STATE_BOUND = "bound";
    public static final String STATE_UNBOUND = "unbound";

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 云机地址 {@code http://host:port}（绑定键；不带路径、不带尾斜杠）。 */
    private String address = "";

    /** 云机报告的机器名（host name），用于"同一台机器换个地址"时收敛旧记录。 */
    private String machine = "";

    /** 云机生成的口令。列表接口里只出掩码。 */
    private String token = "";

    /** 云机给本服起的备注名（绑定请求里的 {@code name}），纯展示。 */
    private String serverName = "";

    /** 绑定时刻（epoch 秒，由云机给出；缺失时服务端补当前时间）。 */
    private long since;

    /** 下发给本机的配置版本号。每次 ERP 保存配置 +1，云机按它判断"要不要重拉"。 */
    private long revision = 1;

    /**
     * 下发配置（白名单键），一行一个 {@code key=value}。
     *
     * <p>不用 JSON 存有两个原因：一是本项目没有可靠的 JSON 解析器（历史上全靠正则），
     * 二是 YAML/MySQL 两端都只需要一个长文本列。值是扁平标量，往返无损。</p>
     */
    private String profile = "";

    /** 最近一次变更时间（epoch 秒）。 */
    private long updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getAddress() {
        return address == null ? "" : address;
    }

    public void setAddress(String address) {
        this.address = address == null ? "" : address;
    }

    public String getMachine() {
        return machine == null ? "" : machine;
    }

    public void setMachine(String machine) {
        this.machine = machine == null ? "" : machine;
    }

    public String getToken() {
        return token == null ? "" : token;
    }

    public void setToken(String token) {
        this.token = token == null ? "" : token;
    }

    public String getServerName() {
        return serverName == null ? "" : serverName;
    }

    public void setServerName(String serverName) {
        this.serverName = serverName == null ? "" : serverName;
    }

    public long getSince() {
        return since;
    }

    public void setSince(long since) {
        this.since = since;
    }

    public long getRevision() {
        return revision;
    }

    public void setRevision(long revision) {
        this.revision = revision;
    }

    public String getProfile() {
        return profile == null ? "" : profile;
    }

    public void setProfile(String profile) {
        this.profile = profile == null ? "" : profile;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(long updatedAt) {
        this.updatedAt = updatedAt;
    }
}
