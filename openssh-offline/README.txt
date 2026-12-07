# OpenSSH offline bootstrap for .130

`.130` 的 Windows 更新/可选功能不可用，`Add-WindowsCapability` 报“指定的服务未安装”。这个包不再依赖 Windows Update，直接用 Win32-OpenSSH 官方二进制安装 sshd。

## 在 `.130` 上执行

1. 把整个目录拷到 `.130` 桌面。
2. 以管理员身份打开 PowerShell：

```powershell
cd "$env:USERPROFILE\Desktop\openssh-offline"
Set-ExecutionPolicy Bypass -Scope Process -Force
.\Install-OfflineOpenSSH.ps1
```

脚本会：

- 解压 `OpenSSH-Win64.zip` 到 `C:\Program Files\OpenSSH`
- 生成主机密钥到 `C:\ProgramData\ssh`
- 写 `sshd_config`（只允许公钥，不允许密码）
- 把内置公钥写到管理员和 `client002` 用户两处
- 建只允许 `192.168.59.129` 和回环访问 22 的防火墙规则
- 注册并启动 `sshd`，最后检查 22 端口

## 从 `.129` 验证

```powershell
ssh -i C:\Users\user\.ssh\id_ed25519_mc client002@192.168.59.130
```

如果连接提示 `Permission denied (publickey)`，在 `.130` 上看：

```powershell
Get-Content C:\ProgramData\ssh\logs\sshd.log -Tail 40
```

## 注意

- 私钥 `id_ed25519_mc` 只留在 `.129`，不要拷到 `.130`。
- 这个包只负责 SSH，不负责 cloud-agent 或云游戏客户端。
