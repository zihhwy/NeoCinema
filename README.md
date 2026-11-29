# 🎬 NeoCinema — Minecraft 1.21.1 多人同步影院模组

![Minecraft](https://img.shields.io/badge/Minecraft-1.21.1-brightgreen?style=flat-square)
![NeoForge](https://img.shields.io/badge/ModLoader-NeoForge%2021.1-orange?style=flat-square)
![Java](https://img.shields.io/badge/Java-21-blue?style=flat-square)
![License](https://img.shields.io/badge/License-MIT-purple?style=flat-square)

> [!IMPORTANT]
> **安装必读（客户端免安装 VLC 外部软件！）**
> 本模组原生对接 **WATERMeDIA 3.0** 硬件加速解码，玩家电脑**无需安装 VLC 等任何外部播放器软件**！
> - **服务端 `mods/`（只装 1 个）**：仅放入 [`neocinema-neoforge-1.21.1-1.1.0.jar`](../../releases/latest)（⚠️ 切勿往服务端放 `watermedia`！）
> - **客户端 `mods/`（共装 3 个）**：同时放入以下 3 个模组即可直接进服观影（制作客户端整合包时直接把这 3 个放进 `mods/` 发给玩家即可）：
>   1. [`neocinema-neoforge-1.21.1-1.1.0.jar`](../../releases/latest)（本放映模组）
>   2. [**WATERMeDIA: Multimedia API (3.0.x)**](https://modrinth.com/mod/watermedia/versions?g=1.21.1&l=neoforge)（解码框架前置）
>   3. [**WATERMeDIA: Binaries (3.0.x)**](https://modrinth.com/mod/watermedia-binaries/versions)（解码二进制库前置，必须一起放，否则启动会提示缺少 `watermedia_binaries`）

**NeoCinema** 是一款专为 **Minecraft 1.21.1 (NeoForge)** 打造的多人高精度同步观影模组。支持在游戏世界内搭建任意尺寸的 **3D 全亮投影幕布**，同时支持**服务器本机视频文件流式播放**与**外链（HTTP/HLS 直链及 B站/YouTube 网页链接）播放**，通过 NTP 时钟校准与 PLL 无感追帧算法保证全服玩家画面分秒不差。

📖 更多专题文档：[**游戏内详细使用教程 (UserGuide.md)**](./Documentation/UserGuide.md) ｜ [**服务端架设与 FRP 穿透配置 (ServerSetup.md)**](./Documentation/ServerSetup.md)

---

## ✨ 核心功能亮点

| 功能模块 | 技术实现与体验 |
| :--- | :--- |
| **📦 免装软件开箱即用** | 原生集成 **WATERMeDIA 3.0 (`FFMediaPlayer` + `GLEngine` + `ALEngine`)**，整合包直接附带模组即可观看，玩家无需在系统安装 VLC（同时保留系统 VLC 作为可选后备） |
| **⏱️ 毫秒级多端同步** | 内置 **NTP 最小 RTT 时钟偏移校准** + **服务端时间轴锚点**；误差 120ms~1.2s 时自动以 `0.95x / 1.05x` 平滑倍速无感追平，告别进度不一致与频繁跳帧爆音 |
| **📂 服务端本地大视频点播** | 基于 JDK 21 虚拟线程的轻量 **HTTP 1.1 Range (`206 Partial Content`)** 流媒体服务，支持 GB 级电影边下边播、秒拖进度条与 HMAC 动态签名防盗链 |
| **🌐 直链 + 视频平台解析** | 原生支持 `.mp4` / `.mkv` / `.webm` / `.m3u8` 直链；支持服务端 `yt-dlp` 解析及客户端 WATERMeDIA 3.0 内置平台解析 |
| **🖥️ 3D 幕布 & 空间音效** | 支持 `1×1` 至 `32×18` 格自由缩放、原比例黑边保持（Letterbox）、零拷贝 GPU 纹理直绑，以及基于屏幕平面的 3D 距离衰减音效 |

---

## 🎥 游戏内播放视频教程（4 步上手）

### 第一步：拿出并放置「放映幕布控制器」
1. **获取方块**：
   - **创造模式**：打开背包切换到 **「NeoCinema 同步影院」** 标签页，取出 **放映幕布控制器**。
   - **生存模式**：使用工作台合成（上下两排共 **6 个铁锭**，中间左右各 **1 个红石粉**，正中心 **1 个遮光玻璃**）。
2. **摆放朝向**：
   - 站在观众席位置，**面向舞台墙面**放下控制器方块。
   - 3D 黑色幕布会自动以该方块为**底部正中心**向上方和左右两侧展开（请确保方块上方留有足够空间）。

### 第二步：右键打开放映台 & 调整巨幕尺寸
1. 对准 **放映幕布控制器** 点击 **鼠标右键**，打开 **「NeoCinema 多人同步放映台」** 图形界面。
2. 调整幕布大小：
   - 点击 **`宽 -` / `宽 +`** 与 **`高 -` / `高 +`** 实时缩放幕布（例如调为 `16格 × 9格` 即标准 16:9 影院巨幕，最大支持 `32×18` 格）。
   - 建议保持 **`比例: 保持原比`**，不同长宽比的视频会自动居中加黑边，画面不拉伸变形。

### 第三步：点播视频（支持外链与服务器本地文件）

#### 🌐 方式 A：在线播放外链 / 直链视频（推荐，零服务端流量）
1. 右键打开放映台，在顶部输入框粘贴视频地址：
   - **直链流媒体**：如 `https://example.com/movie.mp4`、对象存储/网盘直链（Alist/OpenList 等）或 `.m3u8` 直播流地址；
   - **网页视频链接**：如 YouTube / Bilibili 等视频页面链接。
2. 点击右侧绿色的 **「放映」** 按钮，全场玩家画面与声音即刻同步开始播放！

#### 📂 方式 B：播放服务器本机文件夹内的视频
1. **放入视频文件**：启动一次服务器后，服务端根目录会自动创建 **`cinema_videos/`** 文件夹，将 `.mp4` / `.mkv` / `.webm` / `.mov` 等视频文件放入其中（支持建子文件夹分类）。
   - *单机 / 局域网 / 有公网 IP 的服务器*：确保防火墙放行 TCP `28566` 端口即可直接使用，无需改配置。
   - *使用 FRP 内网穿透开服*：请参照下方「FRP 端口与流量说明」配置第 2 条隧道。
2. **游戏内一键选片**：
   - 右键打开放映台，点击输入框下方的 **「▼ 浏览服务端本地视频」**（新放入视频可点旁边的 **「刷新目录」**）；
   - 点击列表中任意视频右侧的 **`[点击放映]`**，全服立即同步开播！

### 第四步：进度同步跳转与 3D 空间音效调节
- **全服同步跳进度**：在控制台中间的**蓝色进度条任意位置左键点击**（或点击 `-15秒` / `+15秒`），服务器内所有观看者会瞬间对齐到同一时间点。
- **播放控制**：点击 **`⏸ 暂停 / ▶ 播放`**、**`⏹ 停止`**、**`循环: 开启/关闭`** 对全服玩家同步生效。
- **3D 距离衰减音效**：
  - **`音量 - / +`**：调节当前幕布主音量（`0% ~ 200%`）；
  - **`范围 - / +`**：设置声音传播半径（默认 `32格`，靠近屏幕声音清晰，走出范围外自动静音，互不干扰）。

---

## 🌐 FRP 内网穿透端口配置 & 流量说明

<details open>
<summary><b>点击查看 FRP 服主配置指南与流量计算方式</b></summary>

### 1. 端口处理方式
- **只放外链 / 直链视频**：**无需额外映射任何端口**，只保留原本的 Minecraft 游戏端口隧道即可。
- **需要放服务端本地 `cinema_videos/` 视频**：
  1. 在 FRP 客户端额外新建一条 TCP（或 HTTP）隧道，将本机 `127.0.0.1:28566` 映射出去（假设 FRP 节点域名为 `frp.example.com`，外部远程端口为 `45678`）。
  2. 打开服务端 `config/neocinema-common.toml`，填写外部访问地址：
     ```toml
     [http_streaming]
         enableHttpServer = true
         httpPort = 28566
         publicBaseUrl = "http://frp.example.com:45678"
     ```

### 2. 流量消耗对比
- **播放外链 / 直链视频（几乎 0 FRP 流量，强烈推荐）**：服务端只通过 MC 游戏连接下发几十字节的 URL 与毫秒级时钟锚点，**真正的视频画面由每个玩家自己的电脑宽带直连目标视频网站下载**，不占服主上传带宽，也不扣 FRP 流量。
- **播放服务器本地视频（消耗 FRP 流量）**：视频数据从服务端经 FRP 隧道发给每个观看玩家，消耗流量约为 `视频大小 × 同时观看人数`。若 FRP 隧道限速较低，建议将本地视频压制为 720p（1.5~2 Mbps）或改用网盘/对象存储直链播放。

</details>

---

## ⌨️ 管理员与命令方块指令 (`/cinema`)

```mcfunction
# 查看服务端 cinema_videos 目录下的本地视频列表
/cinema list

# 在指定坐标幕布播放服务器本机视频
/cinema play <x> <y> <z> local:movie.mp4

# 在指定坐标幕布播放直链或网页视频外链
/cinema play <x> <y> <z> https://example.com/stream.m3u8

# 暂停 / 恢复 / 停止放映
/cinema pause <x> <y> <z>
/cinema resume <x> <y> <z>
/cinema stop <x> <y> <z>

# 全服同步跳转到指定秒数（如 120 秒 = 02:00）
/cinema seek <x> <y> <z> 120

# 修改 3D 幕布尺寸（宽 x 高，单位：格）与主音量
/cinema size <x> <y> <z> 16 9
/cinema volume <x> <y> <z> 1.0

# 查询当前幕布同步状态与播放进度
/cinema status <x> <y> <z>
```

---

## 🛠️ 从源码构建

```bash
git clone https://github.com/zihhwy/NeoCinema.git
cd NeoCinema
./gradlew build
```

构建产物位于 `build/libs/neocinema-neoforge-1.21.1-1.1.0.jar`。

## 📄 开源协议

本项目基于 [MIT License](./LICENSE) 开源。
