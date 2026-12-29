package com.github.cocosoys.mc.webgame.cloud;

import java.io.File;

/**
 * 本地客户端入口文件解析（云游戏客户端与 Eagler 客户端版本共用）。
 *
 * <p>解析顺序（与两份历史实现完全一致）：</p>
 * <ol>
 *   <li>绝对路径 → 存在才返回；</li>
 *   <li>相对路径 → 先找插件数据目录（{@code plugins/WebGame/<path>}）；</li>
 *   <li>再找服务端根目录（{@code <server>/<path>}）。</li>
 * </ol>
 */
public final class ClientFileResolver {

    private ClientFileResolver() {
    }

    /** 按 {@code dataFolder}（插件数据目录）解析相对入口路径；找不到返回 null。 */
    public static File resolve(File dataFolder, String rawPath) {
        if (rawPath == null) {
            return null;
        }
        String path = rawPath.trim();
        if (path.isEmpty()) {
            return null;
        }
        File file = new File(path);
        if (file.isAbsolute()) {
            return file.isFile() ? file : null;
        }
        if (dataFolder != null) {
            File inData = new File(dataFolder, path);
            if (inData.isFile()) {
                return inData;
            }
            File serverRoot = dataFolder.getParentFile() == null
                    ? null : dataFolder.getParentFile().getParentFile();
            if (serverRoot != null) {
                File inServer = new File(serverRoot, path);
                if (inServer.isFile()) {
                    return inServer;
                }
            }
        }
        return null;
    }
}