import { common, Want } from '@kit.AbilityKit'
import { GycPush, PushCallbacks } from '@gycrosskit/push-native'

// 独立编译原生入口，构建过程中不初始化 SDK 或请求系统权限。
export function startAfterConsent(context: common.UIAbilityContext, appKey: string, channel: string,
  events: PushCallbacks, onDrop: (reason: string) => void): void {
  const push = GycPush.shared
  push.onClickDrop = onDrop
  push.start(context, appKey, channel, events)
}

export function onPushWant(want: Want): void {
  GycPush.shared.handleWant(want)
}

export async function onForeground(): Promise<void> {
  await GycPush.shared.refreshAuthorization()
}

export function onConsentWithdrawn(): void {
  GycPush.shared.stop()
}
