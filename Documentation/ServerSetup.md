# 服务端配置说明

## 环境要求

- Minecraft `1.21.1`
- NeoForge `21.1.x`
- Java `21`

服务端 `mods/` 目录只放 `neocinema` 本体，不要放 `watermedia` 和 `watermedia_binaries`。

---

## 配置文件 (`config/neocinema-common.toml`)

首次启动服务端后会自动生成配置文件和 `cinema_videos/` 目录。主要配置项：

```toml
[http_streaming]
    # 是否启用内置的本地视频 HTTP 流服务
    enableHttpServer = true
    httpBindAddress = "0.0.0.0"
    # 本地视频流监听端口，公网服需在防火墙/安全组放行该 TCP 端口
    httpPort = 28566
    # 外部访问地址。有公网 IP 或局域网直连留空即可；FRP 穿透需填外部映射地址
    publicBaseUrl = ""
    # 本地视频存放目录（相对服务端根目录）
    localMediaDir = "cinema_videos"
    # 为本地视频链接附加签名参数，防止端口被外部随便扫走下载
    requireStreamToken = true

[cinema_limits]
    # 操作放映台的权限等级：0 = 所有人可点播，2 = 仅 OP 可控
    controlPermissionLevel = 0
    # 是否允许 OP 开启全服共享 B站高清凭证
    allowSharedBiliCredential = true
    sharedBiliPermissionLevel = 2
    maxScreenWidth = 32
    maxScreenHeight = 18
```

---

## FRP 内网穿透配置

1. **如果只看 B 站、直播或网盘/对象存储直链**：
   不需要多开端口，也不用改配置。服务端只发同步时间戳，视频流量不走服务端。

2. **如果要播服务端 `cinema_videos/` 文件夹里的本地视频**：
   - 在 FRP 客户端多建一条 TCP 或 HTTP 隧道，本地端口填 `28566`。
   - 把分配到的外部地址填进 `neocinema-common.toml` 的 `publicBaseUrl`，例如：
     ```toml
     publicBaseUrl = "http://frp.example.com:45678"
     ```
     （末尾不要加 `/`）
   - 本地视频数据由服务端发给每个观众，穿透流量大约是 `视频体积 × 同时观看人数`。如果穿透带宽较小，建议把视频压到 720p 左右，或者传到直链网盘当外链放。
