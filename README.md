# kk tools

一個原生 Android 工具箱 app，藍牙電量係其中一個工具，用 Java 寫，冇用任何第三方 library，畫面用 Material Design 3 設計（配色、卡片、圓角掣、ripple）。
最低支援 Android 8.0（API 26）。

## 功能

- 列出所有連接住嘅藍牙設備同其電量（要俾藍牙權限；電量靠設備回報，唔回報嘅會顯示「電量未知」）
- 手機電量詳情：電量 %、充電狀態、溫度、電壓、健康度，即時更新
- Material Design 3 畫面

## 直接安裝（最快）

去 GitHub repo 嘅 Releases 頁面下載 `kk-tools.apk`，用 Android 手機撳嚟安裝。
第一次裝 APK 嗰陣，系統可能會問係咪容許呢個來源安裝，揀容許就得。
呢個係試玩版，唔係 Play Store 正式版。v1.8 起所有版本都用同一把簽名 key 簽名，可以直接裝新版覆蓋舊版；v1.7 或之前係每版唔同 key，由嗰啲版本升上嚟要先卸載舊版一次。

## 自己改／自己 build

1. Windows 裝 Android Studio（免費）
2. Open 呢個 folder（`android-trial-app`）
3. 等 Gradle sync 完，撳綠色 ▶ 就會 build 同裝落手機／模擬器

主要程式碼喺：
`app/src/main/java/com/kwok/trialapp/MainActivity.java`

畫面 layout 喺：
`app/src/main/res/layout/activity_main.xml`

## 下載／雲端 build

GitHub Actions 會自動 build APK：

- 普通 push：喺 Actions 頁面下載 artifact 入面嘅 `kk-tools.apk`
- 打版本 tag（例如 `v1.7`）：自動出 Release，APK 喺 Releases 頁面直接下載

## 權限同私隱

- 藍牙電量工具要 `BLUETOOTH_CONNECT` 權限（Android 12+），只用嚟列出連接住嘅設備
- 手機電量詳情唔使權限
- 個 app 冇網絡權限，唔會收集或者傳送任何資料
