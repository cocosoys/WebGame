# cloud-onboard

新增云游戏客户端时的验收工具。完整契约见
`docs/云游戏客户端接入与验收.md`。

## 文件

- `Test-CloudHost.ps1`：检查 TCP、agent、stream；可选起会话并做浏览器视频验收。
- `Test-LiveVideo.js`：用 Edge/Chrome DevTools Protocol 打开播放页，检查 iframe 内
  `<video>` 是否真正出帧（`readyState >= 2` 且宽高 > 0）。

## 依赖

- PowerShell 7（`-SkipCertificateCheck`）
- Node.js 与 `web/node_modules`（`ws`）
- Edge 或 Chrome；默认自动找 Edge，找不到时设置 `CLOUD_TEST_BROWSER`

## 示例

```powershell
# 只验基础设施
.\Test-CloudHost.ps1 -HostIp 192.168.59.130 -CloudKey "<cloud-key>"

# 起会话 + 浏览器视频验收
.\Test-CloudHost.ps1 -HostIp 192.168.59.130 -CloudKey "<cloud-key>" `
  -ClientId 1 -Player CloudCheck -StartSession -Browser
```

`-Browser` 的判定不是“iframe 已加载”，而是 iframe 里的视频真的有了宽高和帧。
