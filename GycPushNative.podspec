Pod::Spec.new do |s|
  s.name = 'GycPushNative'
  s.version = '0.1.0'
  s.summary = 'GY CrossKit iOS 推送注册、在线信号与通知响应桥接'
  s.homepage = 'https://github.com/gycrosskit/push'
  s.license = { :type => 'Apache-2.0', :file => 'LICENSE' }
  s.author = 'GY CrossKit'
  s.source = { :git => 'https://github.com/gycrosskit/push.git', :tag => "native-#{s.version}" }
  s.ios.deployment_target = '15.0'
  s.static_framework = true
  s.source_files = 'ios/Sources/*.{h,m}'
  s.public_header_files = 'ios/Sources/GYCPushBridge.h'
  s.private_header_files = 'ios/Sources/GYCPushFields.h'
  s.frameworks = 'UIKit', 'UserNotifications'
  s.dependency 'JPush', '6.3.0'
  s.dependency 'JCore', '5.6.0'
end
