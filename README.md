# 🎬 NeoCinema — Minecraft 1.21.1 多人同步影院模组

![Minecraft](https://img.shields.io/badge/Minecraft-1.21.1-brightgreen?style=flat-square)
![NeoForge](https://img.shields.io/badge/ModLoader-NeoForge%2021.1-orange?style=flat-square)
![Java](https://img.shields.io/badge/Java-21-blue?style=flat-square)
![License](https://img.shields.io/badge/License-MIT-purple?style=flat-square)

> [!IMPORTANT]
> **客户端观看前置说明（必读）**
> 本模组已内置 `vlcj` 绑定库，但 Minecraft 原生不包含底层音视频硬件解码器。客户端玩家只需在电脑上安装 **64位 [VLC Media Player](https://www.videolan.org/vlc/)**（或在客户端 `mods/` 文件夹中放入 **WATERMeDIA** 模组），启动游戏即可同步观看所有本地视频与外链流媒体！
> 详细服务端架设说明请查阅 [**Documentation/ServerSetup.md**](./Documentation/ServerSetup.md)。

**NeoCinema** 是一款专为 **Minecraft 1.21.1 (NeoForge)** 打造的多人高精度同步观影模组。支持在游戏世界内搭建任意尺寸的 **3D 全亮投影幕布**，同时支持**服务器本机视频文件流式播放**与**外链（HTTP/HLS 直链及 B站/YouTube 网页链接）播放**，通过 NTP 时钟校准与 PLL 无感追帧算法保证全服玩家画面分秒不差。

---

## ✨ 核心功能亮点

| 功能模块 | 技术实现与体验 |
| :--- | :--- |
| **⏱️ 毫秒级多端同步** | 内置 **NTP 最小 RTT 时钟偏移校准** + **服务端时间轴锚点**；误差 120ms~1.2s 时自动以 `0.95x / 1.05x` 平滑倍速无感追平，告别进度不一致与频繁跳帧爆音 |
| **📂 服务端本地大视频点播** | 基于 JDK 21 虚拟线程的轻量 **HTTP 1.1 Range (`206 Partial Content`)** 流媒体服务，支持 GB 级电影边下边播、秒拖进度条与 HMAC 动态签名防盗链 |
| **🌐 直链 + 视频平台解析** | 原生支持 `.mp4` / `.mkv` / `.webm` / `.m3u8` 直链；服务端配合 `yt-dlp` 自动解析 B站 / YouTube 最高 1080p DASH 音画双流并自动透传防盗链 Header |
| **🖥️ 3D 幕布 & 空间音效** | 支持 `1×1` 至 `32×18` 格自由缩放、原比例黑边保持（Letterbox）、零拷贝 DMA `glTexSubImage2D` GPU 纹理上传，以及基于屏幕平面的 3D 距离衰减音效 |

---

## 🚀 快速开始

<details open>
<summary><b>1. 客户端与服务端安装</b></summary>

1. 前往右侧 [**Releases**](../../releases) 下载最新版本的 `neocinema-neoforge-1.21.1-x.x.x.jar`，同时放入**服务端**和**客户端**的 `mods/` 目录。
2. **客户端**：确保系统已安装 64 位 VLC 播放器（默认路径自动识别，无需手动配置）。
3. **服务端**：开放 TCP `28566` 端口（用于传输 `cinema_videos/` 目录下的服务器本地视频文件）。

</details>

<details open>
<summary><b>2. 游戏内放置与控制台操作</b></summary>

- **获取方块**：创造模式在 **NeoCinema 同步影院** 标签页获取 **放映幕布控制器**（生存模式可使用 `6×铁锭 + 2×红石粉 + 1×遮光玻璃` 合成）。
- **打开放映台**：放置控制器方块后，**右键点击**即可打开图形化放映控制台：
  - 点击 **浏览服务端本地视频** 可直接点播服务端 `cinema_videos/` 文件夹中的视频；
  - 在输入框粘贴外链地址点击 **放映** 即可全服同步播放；
  - 点击进度条任意位置，全服观众将同步跳转至目标时间点。

</details>

<details>
<summary><b>3. 管理员与命令方块指令 (<code>/cinema</code>)</b></summary>

```mcfunction
# 查看服务端 cinema_videos 目录下的本地视频列表
/cinema list

# 在指定幕布播放服务器本机视频
/cinema play <x> <y> <z> local:movie.mp4

# 在指定幕布播放直链或网页视频外链
/cinema play <x> <y> <z> https://example.com/stream.m3u8

# 暂停 / 恢复 / 停止放映
/cinema pause <x> <y> <z>
/cinema resume <x> <y> <z>
/cinema stop <x> <y> <z>

# 全服同步跳转到指定秒数
/cinema seek <x> <y> <z> 120

# 修改 3D 幕布尺寸（宽 x 高，单位：格）与主音量
/cinema size <x> <y> <z> 16 9
/cinema volume <x> <y> <z> 1.0

# 查询当前幕布同步状态
/cinema status <x> <y> <z>
```

</details>

---

## 🛠️ 从源码构建

```bash
git clone https://github.com/zihhwy/NeoCinema.git
cd NeoCinema
./gradlew build
```

构建产物位于 `build/libs/neocinema-neoforge-1.21.1-1.0.0.jar`。

## 📄 开源协议

本项目基于 [MIT License](./LICENSE) 开源。
