import { common, Want } from '@kit.AbilityKit'
import { notificationManager } from '@kit.NotificationKit'
import { CallBackMsg, JCollectControl, JCustomMessage, JPushInterface } from '@jg/push'

export interface PushCallbacks {
  registered(id: string): void
  authorization(status: string): void
  failed(reason: string): void
  signal(extras: Record<string, string>, body?: string): void
  captureClickAt(interactionId: string, extras: Record<string, string>, receivedAtMillis: number, body?: string): void
}

function fields(extras?: Record<string, Object>): Record<string, string> | undefined {
  const result: Record<string, string> = {}
  if (extras) {
    for (const key of Object.keys(extras)) {
      const value = extras[key]
      if (typeof value !== 'string' || key === '__proto__') return undefined
      result[key] = value
    }
  }
  return result
}

// SDK 的监听器由进程共享。停止时解除对宿主的引用，旧 Promise 也只能访问原会话。
class Receiver extends CallBackMsg {
  events?: PushCallbacks
  started: boolean = false
  registered: boolean = false

  constructor(events: PushCallbacks) {
    super()
    this.events = events
  }

  onRegister(id: string): void {
    if (id.trim().length > 0) {
      this.registered = true
      this.events?.registered(id)
    }
  }

  onCustomMessage(message: JCustomMessage): void {
    const extras = fields(message.extras)
    if (extras) this.events?.signal(extras, message.content)
  }
}

class Click {
  want: Want
  id: string
  time: number = Date.now()

  constructor(want: Want, sequence: number) {
    const parameters: Record<string, Object> = {}
    if (want.parameters) {
      for (const key of Object.keys(want.parameters)) {
        if (key !== '__proto__') parameters[key] = want.parameters[key]
      }
    }
    this.want = { action: want.action, uri: want.uri, parameters: parameters }
    this.id = `ohos-${this.time}-${sequence}`
  }
}

const MAX_AGE_MS = 300000
const MAX_PENDING = 8

export class GycPush {
  static readonly shared: GycPush = new GycPush()
  private receiver?: Receiver
  private context?: common.ApplicationContext
  private appKey: string = ''
  private channel: string = ''
  private stopped: boolean = false
  private pending: Click[] = []
  private sequence: number = 0
  private timer: number = -1
  private authorizationQuery: number = 0
  private forwarding?: Click
  onClickDrop?: (reason: string) => void

  private constructor() {}

  start(context: common.UIAbilityContext | common.AbilityStageContext, appKey: string, channel: string,
    events: PushCallbacks): void {
    if (!appKey.trim() || !channel.trim()) throw new Error('invalid_push_configuration')
    if (this.appKey && (appKey !== this.appKey || channel !== this.channel)) {
      throw new Error('push_configuration_conflict')
    }
    if (this.receiver) return
    const receiver = new Receiver(events)
    this.receiver = receiver
    this.appKey = appKey
    this.channel = channel
    this.stopped = false
    this.initialize(context, receiver)
    this.refreshAuthorization()
  }

  private async initialize(context: common.UIAbilityContext | common.AbilityStageContext,
    receiver: Receiver): Promise<void> {
    let failure = 'push_privacy_failed'
    try {
      const app = context.getApplicationContext()
      JPushInterface.setAppKey(this.appKey)
      JPushInterface.setChannel(this.channel)
      JPushInterface.setUserRequestNotificationPermission(app, true)
      // SDK 默认会启用部分扩展采集。全部关闭完成前不能初始化或解析 Want。
      JPushInterface.setSmartPushEnable(app, false)
      await Promise.all([
        JPushInterface.setDataInsightsEnable(app, false),
        JCollectControl.setListWifi(app, false),
        JCollectControl.setEnableAppTerminate(app, false)
      ])
      if (!receiver.events) return
      failure = 'push_init_failed'
      JPushInterface.setCallBackMsg(receiver)
      if (!receiver.events) return
      receiver.started = true
      await JPushInterface.init(context)
      if (this.receiver !== receiver) {
        if (this.stopped) JPushInterface.stopPush()
        return
      }
      if (await JPushInterface.isPushStopped() && receiver.events) JPushInterface.resumePush()
      if (!receiver.events) return
      this.context = app
      this.drain()
    } catch (e) {
      if (this.receiver === receiver) {
        const events = receiver.events
        this.stop()
        events?.failed(failure)
      }
      return
    }
    if (!receiver.events) return
    try {
      const id = await JPushInterface.getRegistrationId()
      if (id && !receiver.registered) receiver.onRegister(id)
    } catch (e) {
      // 缓存不可用时仍可通过 onRegister 获得新标识。
    }
  }

  async refreshAuthorization(): Promise<void> {
    const receiver = this.receiver
    if (!receiver) return
    const query = ++this.authorizationQuery
    let status = 'unknown'
    try {
      status = await notificationManager.isNotificationEnabled() ? 'granted' : 'denied'
    } catch (e) {
      // 查询失败不能推断用户已拒绝授权。
    }
    if (query === this.authorizationQuery) receiver.events?.authorization(status)
  }

  // 只交给此入口已识别的推送 Want。隐私同意前不调用 setAppKey 或 setClickWant。
  handleWant(want: Want): void {
    if (this.stopped) return
    this.pending.push(new Click(want, ++this.sequence))
    this.drain()
  }

  // 每次只解析队首。先更新队列再通知宿主，避免回调同步 stop 后旧点击重新入队。
  private drain(): void {
    if (this.timer !== -1) clearTimeout(this.timer)
    this.timer = -1
    const cutoff = Date.now() - MAX_AGE_MS
    while (this.pending.length && this.pending[0].time <= cutoff) {
      this.pending.shift()
      this.onClickDrop?.('expired')
    }
    if (this.pending.length > MAX_PENDING) {
      this.pending.shift()
      this.onClickDrop?.('overflow')
    }
    if (!this.pending.length) {
      this.forwarding = undefined
      return
    }
    const click = this.pending[0]
    const delay = Math.max(0, click.time + MAX_AGE_MS - Date.now())
    this.timer = setTimeout(() => this.drain(), delay)
    if (!this.context || !this.receiver || this.forwarding === click) return
    this.forwarding = click
    this.forward(click, this.receiver, this.context)
  }

  private async forward(click: Click, receiver: Receiver, app: common.ApplicationContext): Promise<void> {
    try {
      // setClickWant 也会触发 onClickMessage。只消费 Promise 返回值，避免双投。
      const message = await JPushInterface.setClickWant(click.want, app)
      if (this.pending[0] !== click || !receiver.events) return
      const extras = message ? fields(message.extras) : undefined
      if (Date.now() - click.time >= MAX_AGE_MS) this.onClickDrop?.('expired')
      else if (!extras) this.onClickDrop?.('invalid')
      else receiver.events.captureClickAt(click.id, extras, click.time, message?.content)
    } catch (e) {
      if (this.pending[0] === click) this.onClickDrop?.('parse_failed')
    } finally {
      if (this.pending[0] === click) {
        this.pending.shift()
        this.drain()
      }
    }
  }

  stop(): void {
    this.stopped = true
    this.pending = []
    this.forwarding = undefined
    this.onClickDrop = undefined
    if (this.timer !== -1) clearTimeout(this.timer)
    this.timer = -1
    const receiver = this.receiver
    this.context = undefined
    this.receiver = undefined
    if (!receiver) return
    receiver.events = undefined
    if (!receiver.started) return
    // turnOffPush 会删除整个应用的厂商 Token，通用库不能替其他推送 SDK 作该决定。
    try {
      JPushInterface.stopPush()
    } catch (e) {
      // 本地监听已失效，平台停止结果仍按 LIMITED 处理。
    }
  }
}
