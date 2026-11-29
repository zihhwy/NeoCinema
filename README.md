# NeoCinema

适用于 **Minecraft 1.21.1 (NeoForge)** 的多人同步放映模组。可以在游戏里搭一块带实体边框的投影幕布，大家一起同步看 B 站视频、番剧电影、直播，或者播放服务端本地文件夹里的视频。

解码依赖客户端的 **WATERMeDIA 3.0**，玩家电脑不需要另外安装 VLC 之类的播放器。

---

## 安装说明

服务端和客户端装的文件不一样，做整合包或开服时注意区分：

- **服务端 `mods/`**：只放 `neocinema-neoforge-1.21.1-x.x.x.jar`。不要把 `watermedia` 放进服务端，那是纯客户端模组，放进去服务端启动会报错。
- **客户端 `mods/`**：需要放 3 个文件：
  1. [`neocinema-neoforge-1.21.1-x.x.x.jar`](../../releases/latest)
  2. [WATERMeDIA: Multimedia API (3.0.x)](https://modrinth.com/mod/watermedia/versions?g=1.21.1&l=neoforge)
  3. [WATERMeDIA: Binaries (3.0.x)](https://modrinth.com/mod/watermedia-binaries/versions)（解码库本体，漏装启动会报错）

> 注意：如果整合包里原本装了 `Create Cinema` 等同样打包了 `org.bytedeco.ffmpeg` 的模组，可能会与 `watermedia` 产生模块冲突，保留其中一个即可。

---

## 目前支持的功能

- **多人进度与倍速同步**：服务端维护播放时间轴，客户端自动校准延迟并微调追帧。支持暂停、跳进度，以及 `0.5x ~ 2.0x` 倍速同步播放。
- **B 站视频 / 番剧电影 / 直播**：
  - 支持直接贴 `BV` 号链接、番剧/电影 `ep`/`ss` 链接，以及 `live.bilibili.com` 直播间链接。
  - 放映台内提供 **B 站官方扫码登录**，登录后可看 `1080P / 1080P60 / 4K` 及大会员正片；服主扫码后也可以打开「全服共享高清」，这样服里其他人不用挨个扫码也能看高画质。
- **B 站弹幕与服内实时弹幕**：
  - 播 B 站视频或直播时会自动加载原版滚动/顶底彩色弹幕，跟随视频暂停和倍速，可选半屏（不挡底部字幕）、满屏或关闭。
  - 服内玩家可以通过放映台底部的输入框或 `/cinema dm <内容>` 发实时弹幕到屏幕上，放本地电影时也能用。
- **服务端本地视频流**：服务端内置了一个支持断点续传（HTTP Range）的轻量文件服务，把 `.mp4` / `.mkv` / `.webm` 丢进服务端 `cinema_videos/` 目录就能在游戏里直接选片播放。
- **影院音响与墙体隔音**：在幕布附近摆放 **影院音响** 可自动接入幕布，支持切换左声道、右声道或环绕混合声道构建 3D 立体声场；实心墙体会削弱并闷化传到室外的声音，墙内夹一层羊毛即可让影院外部静音。
- **实体幕布与遥控器**：幕布有实体碰撞箱和金属背板（绕到背面不会看到反过来的画面），支持自由调宽高（最大默认 `32×18` 格）和声音衰减距离。配对遥控器后可以坐在座位上远程调台。

---

## 基本用法

### 1. 合成与摆放

创造模式可以在「NeoCinema」物品栏里直接拿 **放映幕布控制器** 和 **放映遥控器**。生存模式配方如下：

- **放映幕布控制器**：上下两排铁锭（6 个），中间左右各 1 个红石粉，正中心 1 个遮光玻璃。
- **影院音响**（一次合成 2 个）：左右两列木板（6 个），中间从上到下依次为「铁锭 + 音符盒 + 红石粉」。放下后会自动接入 64 格内最近的幕布，空手右键音响切换左/右/环绕声道，也可拿已配对的遥控器右键指定绑定幕布。
- **放映遥控器**：上排中间 1 个红石火把，中排「铁锭 + 石头按钮 + 铁锭」，下排中间 1 个铁锭。

站在观众席朝舞台方向放下「放映幕布控制器」，幕布会以它为底边中点向上展开。对着幕布任意位置右键都能打开控制台。

手持遥控器对着幕布右键即可完成绑定；之后对着空气右键打开控制台，`Shift + 右键` 快捷暂停/继续。

### 2. 放片说明

- **看 B 站视频 / 直播 / 直链**：把链接贴进输入框点「放映」即可。所有外链视频都是由玩家各自的客户端直接向目标网站请求数据，**不经过 MC 服务端中转，不占服主上行带宽，也不消耗 FRP 流量**。
- **看 YouTube 视频 / 直播**：同样由各客户端自己拉流，国内玩家客户端自身需要有能连上 YouTube 的网络环境，否则只有开代理的人能看。
- **看服务端本地视频**：把视频文件放进服务端根目录自动生成的 `cinema_videos/` 文件夹，在控制台点「本地」列表选择即可。
  - 本地视频需要走服务端 TCP `28566` 端口（可在 `config/neocinema-common.toml` 修改），公网服记得放行防火墙。
  - 如果用 **FRP 内网穿透** 开服且需要播服务端本地视频，需要给 `28566` 端口单独加一条穿透隧道，并在服务端 `config/neocinema-common.toml` 里把 `publicBaseUrl` 改成穿透出来的地址（如 `"http://frp.example.com:45678"`）。注意播本地视频会消耗 `视频大小 × 观看人数` 的穿透流量。

更多配置细节可以参考 [使用说明](./Documentation/UserGuide.md) 和 [服务端配置](./Documentation/ServerSetup.md)。

---

## 常用指令

普通玩家可用：

```mcfunction
# 向附近 128 格内正在播放的幕布发一条弹幕
/cinema dm 内容
```

管理员 / 控制指令（默认全员可用，可在服务端 `neocinema-common.toml` 修改 `controlPermissionLevel = 2` 设为仅 OP 可控）：

```mcfunction
/cinema list
/cinema play <x> <y> <z> local:movie.mp4
/cinema play <x> <y> <z> https://www.bilibili.com/video/BVxxxxxx
/cinema pause <x> <y> <z>
/cinema resume <x> <y> <z>
/cinema stop <x> <y> <z>
/cinema seek <x> <y> <z> <秒数>
/cinema speed <x> <y> <z> <0.25~3.0>
/cinema resync <x> <y> <z>
/cinema size <x> <y> <z> <宽> <高>
/cinema volume <x> <y> <z> <0.0~2.0>
/cinema status <x> <y> <z>
```

---

## 编译构建

需要 Java 21 环境：

```bash
git clone https://github.com/zihhwy/NeoCinema.git
cd NeoCinema
./gradlew build
```

生成的模组文件在 `build/libs/` 目录下。

## 开源协议

[MIT License](./LICENSE)
