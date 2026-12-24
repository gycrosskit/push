// 运行真实 ArkTS 文件，系统和推送 SDK 由替身控制；不加载设备、凭据或网络。
const { test } = require('node:test')
const assert = require('node:assert/strict')
const { readFileSync } = require('node:fs')
const { runInNewContext } = require('node:vm')
const ts = require(process.env.DEVECO_SDK_HOME +
  '/default/openharmony/ets/build-tools/ets-loader/node_modules/typescript')
const source = readFileSync(__dirname + '/../push-native/src/main/ets/GycPush.ets', 'utf8')
const { outputText } = ts.transpileModule(source, {
  compilerOptions: { target: ts.ScriptTarget.ES2021, module: ts.ModuleKind.CommonJS }
})
const tick = () => new Promise(resolve => setImmediate(resolve))

function fixture(t) {
  let now = 500
  const output = []
  const sdk = {
    setAppKey() { output.push('key') },
    setChannel() {},
    setSmartPushEnable() {},
    async setDataInsightsEnable() {},
    async setListWifi() {},
    async setEnableAppTerminate() {},
    setUserRequestNotificationPermission(_, self) { output.push(self ? 'manual' : 'auto') },
    setCallBackMsg(receiver) { sdk.receiver = receiver },
    async init() {},
    async isPushStopped() { return false },
    async getRegistrationId() { return 'cached' },
    async setClickWant(want) { return { extras: want.parameters } },
    stopPush() { output.push('stop') }
  }
  const modules = {
    '@jg/push': { JPushInterface: sdk, JCollectControl: sdk, CallBackMsg: class {} },
    '@kit.NotificationKit': { notificationManager: { async isNotificationEnabled() { return true } } }
  }
  const exports = {}
  runInNewContext(outputText, { exports, require: name => modules[name], Date: { now: () => now },
    setTimeout, clearTimeout })
  const push = exports.GycPush.shared
  push.onClickDrop = reason => output.push(reason)
  t.after(() => push.stop())
  const events = {
    registered: id => output.push(id),
    signal: extras => output.push(extras.id),
    captureClickAt: (_, extras, at) => output.push([extras.id, at]),
    authorization: state => output.push(state),
    failed: reason => output.push(reason)
  }
  return { push, sdk, output, events, manager: modules['@kit.NotificationKit'].notificationManager, advance: ms => { now += ms },
    start: (key = 'test') => push.start({ getApplicationContext: () => ({}) }, key, 'demo', events),
    click: id => push.handleWant({ parameters: { id } }) }
}

test('同意前只缓存，启用幂等且保留原点击时间，注册回调优先于缓存', async t => {
  const { click, start, advance, sdk, output } = fixture(t)
  click('cold')
  advance(200)
  assert.deepEqual(output, [])
  start()
  start()
  assert.throws(() => start('other'), /conflict/)
  sdk.getRegistrationId = async () => {
    sdk.receiver.onRegister('live')
    return 'stale'
  }
  await tick()
  assert.deepEqual(output.filter(Array.isArray), [['cold', 500]])
  assert.deepEqual(output.filter(v => typeof v === 'string'), ['key', 'manual', 'granted', 'live'])
})

test('信号和点击均拒绝混合类型，解析失败后下一条仍可投递', async t => {
  const { push, start, sdk, output, click } = fixture(t)
  start()
  await tick()
  sdk.receiver.onCustomMessage({ extras: { id: 'bad', flag: true } })
  sdk.receiver.onCustomMessage({ extras: { id: 'signal' } })
  push.handleWant({ parameters: { id: 'bad', flag: true } })
  click('ok')
  await tick()
  assert.deepEqual(output.filter(value => value !== 'cached'), ['key', 'manual', 'granted', 'signal', 'invalid', ['ok', 500]])
})

test('未启动时可清空缓存，重新启用后隔离旧监听和迟到点击', async t => {
  const { push, start, click, sdk, output } = fixture(t)
  click('pre')
  push.stop()
  start()
  await tick()
  const old = sdk.receiver
  click('late')
  push.stop()
  start()
  old.onRegister('late')
  old.onCustomMessage({ extras: { id: 'late' } })
  click('current')
  await tick()
  assert.deepEqual(output.filter(Array.isArray), [['current', 500]])
  assert.ok(!output.includes('late'))
})

test('解析队列限八条且串行，首条超时后忽略迟到结果', async t => {
  const { click, advance, start, sdk, output } = fixture(t)
  let finish
  const parsed = []
  sdk.setClickWant = async want => {
    parsed.push(want.parameters.id)
    if (parsed.length === 1) await new Promise(resolve => { finish = resolve })
    return { extras: want.parameters }
  }
  for (let i = 0; i < 9; i++) {
    click(String(i))
    advance(1)
  }
  start()
  await tick()
  assert.deepEqual(parsed, ['1'])
  advance(300000 - 8)
  click('new')
  finish()
  await tick()
  assert.deepEqual(parsed, ['1','2','3','4','5','6','7','8','new'])
  assert.ok(output.includes('overflow') && output.includes('expired'))
  assert.deepEqual(output.filter(Array.isArray).map(item => item[0]), parsed.slice(1))
})

test('异步初始化失败清理旧回调，允许相同配置重试', async t => {
  const { start, sdk, output } = fixture(t)
  sdk.init = async () => { throw new Error() }
  start()
  await tick()
  sdk.receiver.onRegister('late')
  assert.deepEqual(output, ['key', 'manual', 'granted', 'stop', 'push_init_failed'])
  sdk.init = async () => {}
  start()
  await tick()
  assert.equal(output.at(-1), 'cached')
})

test('授权查询只采纳最近一次，拒绝和查询失败分别报告', async t => {
  const { push, start, output, manager } = fixture(t)
  let finish
  manager.isNotificationEnabled = () => new Promise(resolve => { finish = resolve })
  start()
  manager.isNotificationEnabled = async () => false
  await push.refreshAuthorization()
  finish(true)
  await tick()
  manager.isNotificationEnabled = async () => { throw new Error() }
  await push.refreshAuthorization()
  assert.deepEqual(output.filter(v => ['granted', 'denied', 'unknown'].includes(v)), ['denied', 'unknown'])
})

test('关闭扩展采集后才能初始化和解析冷启动点击', async t => {
  const { start, sdk, click, output } = fixture(t)
  const calls = []
  let done
  for (const name of ['setSmartPushEnable', 'setListWifi', 'setEnableAppTerminate', 'setDataInsightsEnable']) {
    sdk[name] = async (_, enabled) => {
      assert.equal(output[0], 'key')
      assert.equal(enabled, false)
      calls.push(name)
      if (name === 'setListWifi') await new Promise(resolve => { done = resolve })
    }
  }
  click('first')
  sdk.init = async () => calls.push('init')
  start()
  await tick()
  assert.equal(calls.includes('init'), false)
  assert.deepEqual(output.filter(Array.isArray), [])
  done()
  await tick()
  assert.deepEqual(calls.sort(), ['init', 'setDataInsightsEnable', 'setEnableAppTerminate', 'setListWifi', 'setSmartPushEnable'])
  assert.deepEqual(output.filter(Array.isArray), [['first', 500]])
})

test('采集设置失败或等待期间撤回同意时均不启动 SDK', async t => {
  const { start, sdk, push, output } = fixture(t)
  sdk.init = async () => output.push('unexpected')
  sdk.setDataInsightsEnable = async () => { throw new Error() }
  start()
  await tick()
  assert.ok(output.includes('push_privacy_failed'))
  let done
  sdk.setDataInsightsEnable = () => new Promise(resolve => { done = resolve })
  start()
  await tick()
  push.stop()
  done()
  await tick()
  assert.ok(!output.includes('unexpected'))
})

test('同意前暂存 Want 独立于宿主后续对参数的修改', async t => {
  const { start, push, output } = fixture(t)
  const parameters = { id: 'original' }
  push.handleWant({ parameters })
  parameters.id = 'changed'
  start()
  await tick()
  assert.deepEqual(output.filter(Array.isArray), [['original', 500]])
})

test('初始化期间的新点击等待 SDK 就绪，避免和早到点击一起被提前消费', async t => {
  const { start, sdk, click, output } = fixture(t)
  let finish
  sdk.init = () => new Promise(resolve => { finish = resolve })
  click('cold')
  start()
  await tick()
  click('warm')
  await tick()
  assert.deepEqual(output.filter(Array.isArray), [])
  finish()
  await tick()
  assert.deepEqual(output.filter(Array.isArray), [['cold', 500], ['warm', 500]])
})

test('淘汰回调中同步撤回同意，后续重新启动不处理旧队列', async t => {
  const { push, click, start, output } = fixture(t)
  push.onClickDrop = () => push.stop()
  for (let i = 0; i < 9; i++) click(String(i))
  start()
  click('current')
  await tick()
  assert.deepEqual(output.filter(Array.isArray), [['current', 500]])
})

test('正文和业务扩展分开转交', async t => {
  const { events, start, sdk, click } = fixture(t)
  const received = []
  events.signal = (extras, body) => received.push([extras.id, body])
  events.captureClickAt = (_, extras, at, body) => received.push([extras.id, at, body])
  sdk.setClickWant = async want => ({ extras: want.parameters, content: 'notification' })
  start()
  await tick()
  sdk.receiver.onCustomMessage({ extras: { id: 'a' }, content: 'message' })
  click('b')
  await tick()
  assert.deepEqual(received, [['a', 'message'], ['b', 500, 'notification']])
})
