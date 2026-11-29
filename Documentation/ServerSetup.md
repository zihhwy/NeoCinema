# 服务端部署与网络配置指南 (Server Setup Guide)

## 1. 基础环境要求
- **Minecraft 版本**：`1.21.1`
- **加载器**：`NeoForge 21.1.x`（推荐 `21.1.121+`）
- **Java 版本**：`Java 21`

## 2. 本地视频文件点播配置
1. 将编译好的 `neocinema-neoforge-1.21.1-1.0.0.jar` 放入服务端 `mods/` 目录并启动一次服务器。
2. 服务端根目录会自动生成 `cinema_videos/` 文件夹。
3. 将任意 `.mp4`、`.mkv`、`.webm`、`.mov` 等视频放入 `cinema_videos/`（支持子目录分类，例如 `cinema_videos/anime/ep01.mp4`）。
4. **端口放行**：
   - 默认内置 HTTP Range 流媒体服务监听在 TCP **`28566`** 端口（可在 `config/neocinema-common.toml` 修改 `httpPort`）。
   - 请在云服务器安全组与系统防火墙中放行该 TCP 端口。
5. **公网/反代地址（可选）**：
   - 默认情况下 `publicBaseUrl = ""`，客户端会自动获取自己连接 Minecraft 服务器所使用的 IP 或域名来请求 `28566` 端口。
   - 若你使用了 FRP 内网穿透或 Nginx HTTPS 反代使得流媒体端口/域名与 MC 服不同，可在 `config/neocinema-common.toml` 设置：
     ```toml
     publicBaseUrl = "http://media.yourserver.com:28566"
     ```

## 3. 外链平台解析 (`yt-dlp`) 配置
- 对于 `.mp4` / `.m3u8` 等标准 HTTP 直链，**无需**任何额外工具即可直接播放。
- 若希望在游戏内直接粘贴 **Bilibili / YouTube / Twitch** 等网页链接播放：
  - **Linux 服务端**：
    ```bash
    sudo curl -L https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp -o /usr/local/bin/yt-dlp
    sudo chmod a+rx /usr/local/bin/yt-dlp
    ```
  - **Windows 服务端**：下载 `yt-dlp.exe` 放入服务端目录或系统 `PATH`，或在 `config/neocinema-common.toml` 中填写完整路径 `ytDlpExecutable = "C:/tools/yt-dlp.exe"`。
  - 如需解析高码率大会员/登录流，可在 `ytDlpExtraArgs` 填入 `"--cookies cookies.txt"`。
