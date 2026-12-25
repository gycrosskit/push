# GY CrossKit Push Native

发布后可使用 `ohpm install @gycrosskit/push-native@0.1.0`。模块依赖 `@jg/push@1.5.1`，不依赖 Kuikly、路由或 UI。

宿主在用户同意隐私协议后调用 `GycPush.shared.start(context, appKey, channel, events)`，授权弹窗由宿主发起。将已识别的推送 Want 从 onCreate、onNewWant 交给 `GycPush.shared.handleWant(want)`，分别通过 PushCallbacks 接收注册、授权、信号和点击。撤回同意时调用 `GycPush.shared.stop()` 清理本地回调和暂存并请求暂停通知，不删除应用共享的厂商 Token。完整接入和限制见仓库 docs/鸿蒙.md。

本模块使用 Apache-2.0 许可，第三方 SDK 遵循其各自许可。
