# 0.1.13

- 目标微博：**16.12.1（versionCode 8311）**
- 锚点：**61/61**（21 个应用 DEX，0 个必需锚点缺失）
- 运行时：AD-01 ~ AD-14 全部注册；AD-14 动态识别 24 个广告服务、1 个传感器
- 新增：
  - `com.sina.weibo.view.FloatingWindow#onLayout` 红包浮层拦截；
  - 按 `init_amount_tv` / `init_rp_layout_rl` 子 View id 精准识别首页右下角
    “必得 xx 元 / 点击激活”浮层并隐藏，不误伤直播、通知等正常悬浮窗。
- 兼容版本：16.12.1 / 16.12.0 / 16.11.0 / 16.10.3
- 测试：84 个 JVM 单测通过，lintDebug / assembleDebug 成功
- 已知残留：H5/小程序内部网页广告不在本模块范围。
