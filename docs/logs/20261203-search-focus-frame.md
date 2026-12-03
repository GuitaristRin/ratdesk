# 开发日志：搜索框焦点描边裁剪修复

- **日期**：2026-12-03
- **版本**：Windows 原生 0.2.4

## 问题与改动

内容页横向裁剪导致搜索框外扩 outline 在滚动视图边缘被截断，视觉上遮挡框体。
将搜索框焦点反馈改为圆角内描边（inset box-shadow），沿用原有 Dusk 缓动；清除按钮焦点及强制颜色模式使用内侧描边。保留搜索、过滤、布局和尺寸，不更改全局裁剪规则。

涉及 frontend/src/style.css、frontend/tests/preview.mjs、frontend/tests/motion.mjs。

## 验证

- node scripts/build-native.mjs、node scripts/offline.mjs：通过；原生应用重新构建。
- node tests/preview.mjs：通过；分别在 940×620、390×620 验证焦点前后搜索框和设备列表边界完全一致，内描边完整，搜索/筛选功能保持。
- node tests/motion.mjs：通过；实际观察暗色模式焦点 box-shadow 的 transitionrun，其他 Dusk 动效保持。
- RatDesk.exe --self-test：通过，隔离回环共享与原生窗口回归正常。未连接任何真实远端设备。
