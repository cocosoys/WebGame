package com.github.cocosoys.mc.webgame.cloud;

import com.github.cocosoys.mc.webgame.spring.entity.CloudClient;

import java.util.List;

/**
 * 设备目录：会话服务需要的全部“云机台账”能力。
 *
 * <p>这是一个<b>窄接口</b>——只暴露编排真正用到的查询，不把 ERP 的增删改、
 * 密钥轮换、证书管理带进来。{@code CloudClientService} 继承它，因此现有实现
 * 不需要第二份对象；调用方（{@code CloudPlayService}）从此只依赖这个接口。</p>
 */
public interface DeviceDirectory {

    /** 按 id 找设备；不存在返回 null。 */
    CloudClient find(String id);

    /** 全部设备，按 ERP 排序（order 升序、id 兜底），与改造前 {@code versions()} 一致。 */
    List<CloudClient> all();

    /** 记录“期望客户端包”，会话起完后回写。 */
    void setPackageReference(String id, String packageId);
}
