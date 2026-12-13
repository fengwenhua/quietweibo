# 0.1.14

- 目标微博：**16.12.1（versionCode 8311）**
- 锚点：**63/63**（21 个应用 DEX，0 个必需锚点缺失）
- 新增：
  - 发现页热搜与“热点/星品”Tab 之间的品牌横条（如“vivo S70 新品发布”）拦截。
  - 该卡片是 `CardCollapsableGridView` 承载的 `CardGrid`，`PageCardInfo#isAd()` 为 false；
    改为检查每个 `CardGridItem` 的 `action_log`（`adid=...`）、
    `simg.s.weibo.com/ads/...` 图片路径与 `promotion` 字段。
  - 命中后隐藏整张卡并把布局高度压到 0，避免留下空白；普通热搜网格不受影响。
- 新增图文详情“相关推荐”广告拦截：
  - `NewCardBigPicView#update` 检查相邻标题是否含“广告”，或带右侧关闭 X
    （`DotIconView2` / `title_dot_right`）作为广告结构指纹，
    命中后把标题条、分割线、横幅整组隐藏并压 0 高；
  - 补充 `CardBigPic` 子项 `adid/promotion` 数据层识别和 `BannerItemView#bind` 兜底。
- 兼容版本：16.12.1 / 16.12.0 / 16.11.0 / 16.10.3
- 测试：84 个 JVM 单测通过，lintDebug / assembleDebug 成功，真机确认品牌横条与图文详情“相关推荐”广告整组消失且无空白
- 已知残留：H5/小程序内部网页广告不在本模块范围。
