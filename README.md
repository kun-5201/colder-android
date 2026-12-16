# colder Android

colder 安卓版：原生 Kotlin，零第三方依赖。

- 包名 `com.kun5201.colder`，minSdk 26
- 六平台：网易 / QQ / 酷狗 / 汽水 / 波点 / Apple Music
- 落雪自定义源：内置 pdone 17 源（URL 现拉、最新优先、可禁用/删除、删后不复活），支持 URL 导入与本地 .js 导入
- 首页壁纸视频（Looksets）、滑切换平台、点壁纸进播放器、壁纸播放键控制音乐
- 播放器两行歌词（点开多行）、私人漫游点击就播+自动续批、播放记忆、软件内日志
- 构建：GitHub Actions `gradle assembleDebug`，debug 签名可直接安装

未做：各平台登录、Apple Music 整首（安卓只有 30 秒试听）、舞台、云盘、评论/收藏同步、通知栏媒体控制。
