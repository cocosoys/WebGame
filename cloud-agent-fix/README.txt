# cloud-agent-fix

用于把 `.130` 上缺失的 `cloud-session-agent` 补起来，只动 8090 会话代理，不动 `stream-server` 和现有配置。

## 包含

- `cloud-session-agent.exe`：会话代理，和 `cloud-stream` 仓库 2026-11-26 构建产物一致
- `cloud-session-agent.cs`：对应源码
- `Install-CloudSessionAgent.ps1`：安装脚本

## 在 `.130` 上执行

1. 把整个 `cloud-agent-fix` 目录拷到 `.130`。
2. 以 **管理员身份** 打开 PowerShell。
3. 进入目录后执行：

```powershell
Set-ExecutionPolicy Bypass -Scope Process -Force
.\Install-CloudSessionAgent.ps1
```

脚本会自动：

- 从正在运行的 `stream-server.exe` 找到安装根目录（默认 `C:\Program Files\cloud-stream`）
- 放好 `tools\agent\cloud-session-agent.exe`
- 建 `games\saves`、`games\instances`、`games\clients\1.12.2-Forge_14.23.5.2864\mods`
- 创建 8090 防火墙入站规则
- 创建 `http://+:8090/` 的 URL ACL
- 注册并启动 `MCStreamAgent` 计划任务（登录触发 + 每分钟兜底）
- 本机验证 8090 是否监听

如果安装目录不是 `C:\Program Files\cloud-stream`，显式指定：

```powershell
.\Install-CloudSessionAgent.ps1 -Root 'D:\cloud-stream'
```

## 验证

在 `.130` 上：

```powershell
Get-Process cloud-session-agent
netstat -ano | findstr :8090
Get-Content "$env:ProgramFiles\cloud-stream\logs\agent.log" -Tail 30
```

在 WebGame 主机 `.129` 上：

```powershell
Test-NetConnection 192.168.59.130 -Port 8090
curl.exe -H "Authorization: Bearer <cloud_key>" http://192.168.59.130:8090/health
```

## 注意

这个脚本只解决“8090 没人监听”的问题，不负责游戏客户端和 `game.enabled`。8090 通了以后，如果 `/cloud/auto` 继续报错，下一层通常是：

- `cloud-clients.yml` 里 `package_id` 还是空，没有把已有的 `cloud-client.zip` 下发给云机；
- `games/clients/1.12.2-Forge_14.23.5.2864` 里没有真实客户端；
- `stream-server` 的 `game.enabled=false`，`game/start` 会被拒绝。
