# cloud-ssh-bootstrap

给 `.130` 一次性开启 OpenSSH Server，只允许从 `.129` 登录，使用内置公钥，默认关闭密码登录。

## 在 `.130` 上操作

1. 把整个目录拷到 `.130`。
2. 打开普通 PowerShell，进入目录，执行：

```powershell
.\enable-ssh.cmd -ClientAddress 192.168.59.129
```

如果当前不是管理员，脚本会弹一次 UAC；同意后它会在新窗口里继续并留在那里显示报告。

3. 等到最后出现：

```text
[ok] self-test: key login over 127.0.0.1 passed
[ok] password authentication is off
```

如果自检失败，先不要关闭窗口，把报告贴回来。若提示账户是空密码，按文档先在 `.130` 上执行：

```powershell
net user <账户名> *
```

设置一个密码，再重新运行脚本。

## 装完后从 `.129` 连接

先确认 `.130` 的账户名（在 `.130` 上执行 `whoami`，取反斜杠后面那段），然后：

```powershell
ssh -i C:\Users\user\.ssh\id_ed25519_mc <账户名>@192.168.59.130
```

内置公钥对应 `.129` 上的 `C:\Users\user\.ssh\id_ed25519_mc`，不要用错私钥。

## 安全边界

- 只放行 `192.168.59.129` 和回环访问 22；
- 系统自带的“允许任意来源”的 OpenSSH 规则会被禁用；
- 公钥自检通过后才关闭密码登录；
- 不修改账户密码、不碰 SAM。
