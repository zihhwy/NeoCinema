# 服务端部署、FRP 转发与网络配置指南 (Server Setup Guide)

## 1. 基础环境要求
- **Minecraft 版本**：`1.21.1`
- **加载器**：`NeoForge 21.1.x`（推荐 `21.1.121+`）
- **Java 版本**：`Java 21`
- **服务端模组安装**：服务端 `mods/` 目录**仅需放入** `neocinema-neoforge-1.21.1-1.1.0.jar`（请勿放入纯客户端前置 `watermedia` 与 `watermedia_binaries`）。

---

## 2. 本地视频文件点播配置
1. 启动一次服务器，服务端根目录会自动生成 `cinema_videos/` 文件夹。
2. 将任意 `.mp4`、`.mkv`、`.webm`、`.mov` 等视频放入 `cinema_videos/`（支持子目录分类，例如 `cinema_videos/anime/ep01.mp4`）。
3. **直连/云服务器端口放行**：
   - 默认内置 HTTP Range 流媒体服务监听在 TCP **`28566`** 端口（可在 `config/neocinema-common.toml` 修改 `httpPort`）。
   - 若为公网云服务器，请在安全组与系统防火墙中放行 TCP `28566` 端口；`publicBaseUrl` 留空即可自动按玩家进服 IP 拼接。

---

## 3. FRP 内网穿透开服专属配置 & 流量计算

### 3.1 端口映射怎么配？
- **情况一：只播放外链 / 直链视频**
  - **无需额外映射任何端口**，保持原有的 Minecraft 游戏端口隧道即可。
- **情况二：需要播放服务端本地 `cinema_videos/` 视频**
  1. 在 FRP 客户端新建第 2 条隧道（TCP 或 HTTP 隧道均可），本地指向 `127.0.0.1:28566`。
  2. 假设你的 FRP 节点地址是 `frp.example.com`，分配的远程外部端口是 `45678`，打开服务端 `config/neocinema-common.toml` 修改 `publicBaseUrl`：
     ```toml
     [http_streaming]
         enableHttpServer = true
         httpPort = 28566
         # 填写你的第 2 条 FRP 隧道外部访问地址（结尾不要带斜杠）
         publicBaseUrl = "http://frp.example.com:45678"
     ```
     *(若使用的是绑定域名的 HTTP/HTTPS 隧道，直接填 `"http://你的域名"` 即可，无需带端口号。)*

### 3.2 流量与带宽怎么算？
- **在线播放直链 / 外链视频（推荐 FRP 服主使用）**：
  - 服务端**不中转视频流**，仅通过 MC 原生网络包发送几十字节的同步时间戳；视频画面由每位玩家的电脑宽带直接向目标视频服务器请求。
  - **FRP 流量消耗**：整场电影仅消耗几十 KB 同步信令，**几乎为 0**，不占服主上行带宽。
- **播放服务器本地视频 (`local:xxx.mp4`)**：
  - 视频文件从你的电脑硬盘经家庭上行与 FRP 节点分发给每位观看玩家。
  - **FRP 流量消耗**：约为 `视频文件大小 × 同时观看人数`；瞬时带宽约为 `视频码率 × 同时观看人数`。建议 FRP 限速服主将本地视频压制在 720p（1.5~2 Mbps）以内，或上传至对象存储/网盘获取直链后按外链方式播放。

---

## 4. 外链平台解析 (`yt-dlp`) 配置（可选）
- 对于 `.mp4` / `.m3u8` 等标准 HTTP 直链，**无需**任何额外工具即可直接播放。
- 在 `v1.1.0+` 中，即使服务端未安装 `yt-dlp`，网页外链也会自动交由客户端 **WATERMeDIA 3.0** 内置解析器处理。
- 若希望由**服务端统一解析** Bilibili / YouTube（例如配合服务端大会员 `cookies.txt` 提取高码率流）：
  - **Linux 服务端**：
    ```bash
    sudo curl -L https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp -o /usr/local/bin/yt-dlp
    sudo chmod a+rx /usr/local/bin/yt-dlp
    ```
  - **Windows 服务端**：下载 `yt-dlp.exe` 放入服务端目录或系统 `PATH`，或在 `config/neocinema-common.toml` 中填写完整路径 `ytDlpExecutable = "C:/tools/yt-dlp.exe"`，需要 Cookies 时可填写 `ytDlpExtraArgs = "--cookies cookies.txt"`。
