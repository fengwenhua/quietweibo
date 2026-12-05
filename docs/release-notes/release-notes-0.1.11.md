# 0.1.11

- 继续拦截新版首页右下角红包/任务浮层：
  - 结构扫描 `com.sina.weibo.business.floating.*` 的 `boolean h()`；
  - 兼容 `StreamFloatRpViewCenter`；
  - 拦截 WBox 图片悬浮 `WBXAdPicFloatView#isValid`。
- 继续适配微博 16.12.0（8299）。
