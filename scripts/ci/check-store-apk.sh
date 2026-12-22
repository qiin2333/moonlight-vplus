#!/usr/bin/env bash
# 检查应用商店渠道（juhaokan）的 APK：合并后的 Manifest、dex 和随包的法律文本要符合渠道规则。
# 源码里的约定有单测（app/src/testJuhaokan），但 Manifest 合并成了什么、R8 最后留下了哪些代码，
# 只有产物说了算。
#
# 用法: check-store-apk.sh [--minified] <apk>
#   --minified  传入经过 R8 的 release 包，额外断言境外接口的地址已经不在这个包里。
#                debug 包不做这个断言：javac 和 kotlinc 不会删除常量条件分支后面的代码。
#
# 需要 aapt2（从 $ANDROID_HOME/build-tools 里找，也可以用 AAPT2 指定）、unzip、strings。
set -euo pipefail

minified=0
if [[ "${1:-}" == "--minified" ]]; then
  minified=1
  shift
fi
apk="${1:-}"
if [[ -z "$apk" || ! -f "$apk" ]]; then
  echo "usage: $0 [--minified] <apk>" >&2
  exit 2
fi

if [[ -n "${AAPT2:-}" ]]; then
  aapt2="$AAPT2"
else
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  aapt2="$(ls -d "$sdk"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1 || true)"
fi
if [[ -z "$aapt2" || ! -x "$aapt2" ]]; then
  echo "aapt2 not found: set ANDROID_HOME or AAPT2" >&2
  exit 2
fi

failed=0

expect_absent() {
  local what="$1" haystack="$2"
  shift 2
  local needle
  for needle in "$@"; do
    if grep -Fq -- "$needle" <<< "$haystack"; then
      echo "::error file=${apk}::$what still contains '$needle'"
      failed=1
    else
      echo "ok       $what: no '$needle'"
    fi
  done
}

expect_present() {
  local what="$1" haystack="$2"
  shift 2
  local needle
  for needle in "$@"; do
    if grep -Fq -- "$needle" <<< "$haystack"; then
      echo "ok       $what: has '$needle'"
    else
      echo "::error file=${apk}::$what is missing '$needle'"
      failed=1
    fi
  done
}

report_only() {
  local what="$1" haystack="$2"
  shift 2
  local needle
  for needle in "$@"; do
    if grep -Fq -- "$needle" <<< "$haystack"; then
      echo "present  $what: '$needle'"
    else
      echo "absent   $what: '$needle'"
    fi
  done
}

echo "== $apk"
"$aapt2" dump badging "$apk" | grep -E "^package:|^application-label:" || true

# ---- 合并后的 Manifest ----
manifest=$("$aapt2" dump xmltree --file AndroidManifest.xml "$apk")

expect_absent "merged manifest" "$manifest" \
  android.permission.REQUEST_INSTALL_PACKAGES \
  android.permission.INSTALL_PACKAGES \
  android.permission.RECEIVE_BOOT_COMPLETED \
  com.limelight.utils.UpdateDownloadReceiver \
  com.limelight.utils.ConfigurationSyncReceiver \
  com.google.android.gms.measurement \
  android.permission.ACCESS_ADSERVICES_AD_ID

expect_present "merged manifest" "$manifest" \
  com.limelight.distribution.StoreComponentFactory

# 同意页和协议全文页只能从应用内部打开。
for activity in com.limelight.legal.ConsentActivity com.limelight.legal.LegalDocumentActivity; do
  # aapt2 的输出按元素分块：先是一行“E: activity”，后面是它的属性。布尔值的新旧写法分别是 false 和 0x0。
  exported=$(awk -v target="$activity" '
    function flush() { if (name == target && exported != "") { print exported; done = 1; exit } }
    /^ *E: / { flush(); name = ""; exported = ""; next }
    /:name\(0x01010003\)=/ { if (match($0, /"[^"]*"/)) name = substr($0, RSTART + 1, RLENGTH - 2) }
    /:exported\(0x01010010\)=/ { exported = ($0 ~ /=(false|0x0)$/) ? "false" : "true" }
    END { if (!done) flush() }
  ' <<< "$manifest")
  if [[ "$exported" == false ]]; then
    echo "ok       merged manifest: $activity is not exported"
  else
    echo "::error file=${apk}::$activity must be declared with android:exported=\"false\""
    failed=1
  fi
done

echo
echo "== manifest permissions"
grep -o 'android.permission.[A-Z_]*' <<< "$manifest" | sort -u | sed 's/^/         /'

# ---- dex ----
echo
dex_strings=$(unzip -p "$apk" 'classes*.dex' | strings -n 6)

# 渠道包不依赖 Firebase，开源版的统计与崩溃上报代码也不参与编译。
expect_absent "dex" "$dex_strings" \
  com/google/firebase crashlytics com/google/android/gms com/google/android/datatransport

# 渠道包不与中华人民共和国境外的服务器通信（协议附件三第 14 项）：下面这些地址在渠道包里都不该再有。
foreign_hosts=(
  img-api.pipw.top
  picsum.photos
  stun.moonlight-stream.org
  public.easytier.top
  api.github.com
  github.com/login/device
  ghproxy.link
)
if [[ "$minified" == 1 ]]; then
  expect_absent "dex" "$dex_strings" "${foreign_hosts[@]}"
else
  report_only "dex (not asserted for debug builds)" "$dex_strings" "${foreign_hosts[@]}"
fi

expect_present "dex" "$dex_strings" www.alkaidlab.cn

echo
echo "== left for the maintainer to decide (browser links and the backup checksum)"
report_only "dex" "$dex_strings" github.com raw.githubusercontent.com www.alkaidlab.com android_id
report_only "manifest" "$manifest" android.permission.CAMERA android.permission.MANAGE_EXTERNAL_STORAGE \
  android.permission.WRITE_SECURE_SETTINGS android.permission.READ_PRIVATE_SETTINGS \
  android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS

# ---- 随包的法律文本 ----
echo
entries=$(unzip -Z1 "$apk")
expect_present "apk entries" "$entries" \
  assets/legal/user_agreement_zh.md assets/legal/user_agreement_en.md \
  assets/legal/privacy_policy_zh.md assets/legal/privacy_policy_en.md

legal_text=$(unzip -p "$apk" 'assets/legal/*.md' || true)
if grep -q '【联系邮箱】\|\[contact email\]' <<< "$legal_text"; then
  # 仓库里的文本故意留空，替换成真实邮箱是上架前的事；这里只提醒，不算失败。
  echo "::warning file=${apk}::legal texts still contain the contact email placeholder"
fi

echo
if [[ "$failed" != 0 ]]; then
  echo "FAILED: $apk does not meet the store channel rules"
  exit 1
fi
echo "PASSED: store channel checks for $apk"
