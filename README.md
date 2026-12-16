# colder Android

colder 安卓版：原生 Kotlin，零第三方依赖。

- 包名 `com.kun5201.colder`，minSdk 26
- 六平台：网易 / QQ / 酷狗 / 汽水 / 波点 / Apple Music
- 落雪自定义源：内置 pdone 17 源（URL 现拉、最新优先、可禁用/删除、删后不复活），支持 URL 导入与本地 .js 导入
- 首页壁纸视频（Looksets）、滑切换平台、点壁纸进播放器、壁纸播放键控制音乐
- 播放器两行歌词（点开多行）、私人漫游点击就播+自动续批、播放记忆、软件内日志
- 构建：GitHub Actions `gradle assembleDebug`，debug 签名可直接安装

- 登录：网易/QQ/酷狗/汽水/波点网页登录+粘贴 Cookie，凭证 AndroidKeyStore 加密落盘；Apple Music token 保存
- 舞台：10 个舞台（001/002/008/010/012/020/027/504/519/664）WebView 全屏，歌词 init/tick/beat 协议同 iOS
- 云盘：网易/QQ/酷狗；评论读/发（网易发表）；收藏本地+网易/QQ 官方同步；我的歌单/新建/删除/加入歌单
- 通知栏媒体控制：前台服务+MediaSession，上一首/播放暂停/下一首/拖进度
- 音质 7 档选择、定时关闭、下载到 Music/colder、开幕壁纸视频、横屏 6 列

未做/如实：Apple Music 整首（安卓无接口，只有 30 秒试听）；汽水/波点无官方排行榜、云盘、评论接口；酷狗/汽水/波点歌单增删与发评论无可用接口时如实提示。
