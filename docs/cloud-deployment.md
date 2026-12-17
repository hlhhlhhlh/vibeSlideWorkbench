# 云端部署

部署本分支时，先在云端的 MySQL 8.4 空库中执行 `src/main/resources/mysql.sql`。同库部署只需初始化一次。有旧账号或旧图库时请改用 [迁移流程](implementation.md)。在云服务进程环境中设置 `SLIDEBRANCH_MYSQL_URL`、`SLIDEBRANCH_MYSQL_USER` 和 `SLIDEBRANCH_MYSQL_PASSWORD`。首次邮箱验证后需要管理员审核，发布图片同样需要审核。管理员由 `SLIDEBRANCH_CLOUD_ADMIN_EMAIL` 指定，首次验证直接启用。


云端 JAR 运行在有 systemd 的 Linux 服务器上。服务器需要 Java 21、Bash、`curl`、`flock` 和 SSH 服务。

## 服务器首次配置

1. 准备一个专用 SSH 用户，将部署密钥的公钥放入该用户的 `~/.ssh/authorized_keys`。服务器管理员运行 `sudo loginctl enable-linger <部署用户>`，使该用户的服务在开机后运行并在退出 SSH 后继续运行。
2. 把仓库的 [slidebranch-cloud.service](../packaging/cloud/slidebranch-cloud.service) 复制到服务器。在部署用户的 SSH 会话里，从该文件所在的目录执行下面的命令。

   ```bash
   install -d -m 700 ~/.config/slidebranch-cloud ~/.local/share/slidebranch-cloud
   mkdir -p ~/.config/systemd/user
   install -m 644 slidebranch-cloud.service ~/.config/systemd/user/slidebranch-cloud.service
   systemctl --user daemon-reload
   systemctl --user enable slidebranch-cloud.service
   ```

3. 创建 `~/.config/slidebranch-cloud/cloud.env`，并将文件权限设为 `600`。把下列示例中的路径、邮箱、域名和 SMTP 授权码换成实际值。已有实例可将 `SLIDEBRANCH_CLOUD_DATA` 指向当前数据目录，并给部署用户写权限。切换前停止占用同一端口的旧进程。

   ```dotenv
   SLIDEBRANCH_CLOUD_DATA=/home/slidebranch/.local/share/slidebranch-cloud
   SLIDEBRANCH_CLOUD_PORT=8090
   SLIDEBRANCH_CLOUD_PUBLIC_URL=https://slides.example.com
   SLIDEBRANCH_CLOUD_ADMIN_EMAIL=admin@example.com
   SLIDEBRANCH_SMTP_USERNAME=sender@example.com
   SLIDEBRANCH_SMTP_PASSWORD="填入授权码"
   ```

4. 公网访问时，将 HTTPS 反向代理指向 `127.0.0.1:8090`，并对 `/authorize` 及其子路径按来源 IP 限流。自定义监听端口时，同时更新反向代理和发布脚本的健康检查端口。

在 `cloud.env` 中将 `SLIDEBRANCH_CLOUD_ALLOWED_EMAILS_FILE` 指向 [邮箱白名单](../packaging/cloud/allowed-emails.txt.example) 的实际路径。每行填写一个可登录邮箱，包含管理员邮箱，`#` 开头的行作为注释。白名单保存后即生效。

使用公网 IPv4 的 HTTP 测试部署时，服务器和 Electron 的 [地址配置](../packaging/cloud/slidebranch-cloud.env.example) 都填写 `SLIDEBRANCH_CLOUD_ORIGIN=http://你的IPv4` 和 `SLIDEBRANCH_CLOUD_ALLOW_HTTP=true`。服务器保留 `cloud.env` 的 SMTP 设置。若同时设置旧的 `SLIDEBRANCH_CLOUD_PUBLIC_URL`（服务器）或 `SLIDEBRANCH_CLOUD_URL`（客户端），旧键优先。将 [路由配置](../packaging/cloud/slidebranch-routes.nginx.conf) 安装为 `/etc/nginx/snippets/slidebranch-routes.conf`，将 [HTTP 站点配置](../packaging/cloud/slidebranch-ipv4.nginx.conf) 中的 `SLIDEBRANCH_PUBLIC_IPV4` 换成实际地址。把 [主页](../packaging/cloud/homepage/index.html) 及 `site.css` 放入 `/srv/slidebranch/site`，Electron 便携包放入 `/srv/slidebranch/downloads`。

## 公网 IPv4 的 HTTPS

1. 开放 TCP `80` 和 `443`。安装 Certbot 5.4 或更新版本，让 `http://公网IPv4/.well-known/acme-challenge/` 对应 `/srv/slidebranch/site/.well-known/acme-challenge/`，为公网 IPv4 申请 `shortlived` 证书。首次申请需注册证书账户。 [Let’s Encrypt 的 IPv4 证书配置](https://letsencrypt.org/2026/03/11/shorter-certs-certbot)
2. 安装 [TLS 站点配置](../packaging/cloud/slidebranch-ipv4-tls.nginx.conf)，把 `SLIDEBRANCH_PUBLIC_IPV4` 换成实际地址，确认证书路径与 Certbot 签发结果一致。运行 `nginx -t` 后重载 Nginx，从公网验证 `https://公网IPv4/` 和 `/api/gallery`。
3. 将服务器和 Electron 的 `SLIDEBRANCH_CLOUD_ORIGIN` 切到 `https://公网IPv4`，并把 `SLIDEBRANCH_CLOUD_ALLOW_HTTP` 设为 `false`。使用 [HTTP 跳转配置](../packaging/cloud/slidebranch-ipv4-redirect.nginx.conf) 替换 HTTP 站点配置，保留 `80` 端口的 ACME 路径供自动续期。
4. 将 [续期钩子](../packaging/cloud/reload-nginx-after-renewal.sh) 以 `755` 权限安装到 `/etc/letsencrypt/renewal-hooks/deploy/`。确认 Certbot 的续期定时器处于启用状态，运行 `certbot renew --dry-run --run-deploy-hooks` 验证续期和重载。

## 手动发布

在仓库根目录运行 `mvn package`。构建成功后，用 Bash 上传并发布云端 JAR。示例中的 `slidebranch@server` 换成已配置的 SSH 部署账号和地址，最后一个参数填服务器本机的云服务端口。

```bash
release="slidebranch-cloud-$(date +%s)-$$.upload"
scp target/slidebranch-cloud.jar "slidebranch@server:$release"
ssh slidebranch@server "bash -s -- '$release' 8090" < packaging/cloud/activate-release.sh
```

[发布脚本](../packaging/cloud/activate-release.sh) 更新 `~/.local/lib/slidebranch-cloud/slidebranch-cloud.jar`，重启服务并检查服务器本机的 `/api/gallery`。检查失败时会尝试恢复上一版。服务日志可通过 `journalctl --user -u slidebranch-cloud.service` 查看。
