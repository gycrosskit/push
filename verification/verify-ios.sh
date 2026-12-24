#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export PUSH_SOURCE="$PWD"
out="$PWD/build/native-ios-compile"
unset PUSH_FRAMEWORK_DIR
case "${1:-}" in
  --native-only) ;;
  '')
    export PUSH_FRAMEWORK_DIR="$PWD/verification-consumer/build/bin/iosSimulatorArm64/debugFramework"
    test -f "$PUSH_FRAMEWORK_DIR/PushConsumer.framework/PushConsumer" || {
      echo '先执行独立消费工程 linkDebugFrameworkIosSimulatorArm64' >&2
      exit 1
    }
    ;;
  *) echo 'Usage: verification/verify-ios.sh [--native-only]' >&2; exit 2 ;;
esac
mkdir -p "$out"
cp verification/ios/{Podfile,main.swift} "$out/"
cd "$out"
pod install
for spec in 'JCore (5.6.0)' 'JPush (6.3.0)' 'JVerification (3.4.7)'; do
  grep -F "  - $spec" Podfile.lock
done
xcodebuild -workspace PushProbe.xcworkspace -scheme PushProbe \
  -configuration Debug -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath "$out/DerivedData" ARCHS=arm64 ONLY_ACTIVE_ARCH=YES \
  CODE_SIGNING_ALLOWED=NO IPHONEOS_DEPLOYMENT_TARGET=15.0 build
binary="$out/DerivedData/Build/Products/Debug-iphonesimulator/PushProbe.app/PushProbe"
xcrun lipo "$binary" -verify_arch arm64
