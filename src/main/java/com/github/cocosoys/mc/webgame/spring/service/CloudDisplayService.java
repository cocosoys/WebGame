package com.github.cocosoys.mc.webgame.spring.service;

import com.github.cocosoys.mc.soyshttpovermc.util.AjaxResult;
import com.github.cocosoys.mc.webgame.spring.entity.CloudDisplayProfile;

import java.util.List;

/**
 * 云游戏显示参数（全局默认 + 每台云机覆盖）。
 *
 * <p>解析顺序：云机自己的行 → 全局行 → 出厂默认。任何一层坏了都不应该让会话起不来，
 * 所以 {@link #resolve(String)} 永远返回一个可用的对象。</p>
 */
public interface CloudDisplayService {

    /** 解析某台云机最终生效的显示参数（clientId 为空时就是全局默认）。 */
    CloudDisplayProfile resolve(String clientId);

    /** 列表：全局一行（可能不存在）+ 每台机器的覆盖行，供 ERP 编辑。 */
    List<CloudDisplayProfile> list();

    /** 保存一行：scope 为空按全局处理。参数做范围校验，不合法退回默认值。 */
    AjaxResult save(String scope, CloudDisplayProfile body);

    /** 删掉某台机器的覆盖行（回落全局）。 */
    AjaxResult reset(String clientId);

    /** 下发用的 JSON 片段（扁平键，agent 端按名字取，不做嵌套解析）。 */
    String prepareJson(String clientId);
}
