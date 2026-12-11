# Readmoo mooInk 6" (E60QP2) 軟改與活化專案

本專案針對 Readmoo mooInk 6 吋（型號 `E60QP2`、Netronix `ntx_6sl` / NXP i.MX6SL、Android 4.4.2 韌體 `v3.6.1.4940+`），在不破壞原本讀墨閱讀功能的前提下，提供原廠分區備份、ADB 開機映像製作工具、KOReader 安裝流程，以及獨立直連的 16 灰階電子紙天氣看板 App。

> ⚠️ **安全與著作權說明**：本倉庫僅包含自寫腳本、Android App 原始碼與說明文件；**不包含** Readmoo 原廠韌體、個人裝置校準備份或第三方 APK（已透過 `.gitignore` 排除）。任何刷寫操作前請務必先完成原廠備份，風險自負。

---

## 目錄結構

- `usb_probe.py`：100% 唯讀的高頻 USB 監聽腳本，用來捕捉短暫的 U-Boot Fastboot 視窗
- `bootimg_inspect.py`：零依賴的 Android `boot.img` 標頭解析與 ramdisk 解包工具
- `build_adb_bootimg.py`：由備份的原廠 `boot.img` 製作保留原廠核心、僅開啟 `mass_storage,adb` 的 `boot.img`
- `eink_dash_app/`：專為 E60QP2（`1072 × 1448`，Android 4.4 / API 19）編譯的電子紙看板與啟動器原始碼與建置腳本 `build_apk.sh`
- `dashboard_server/`：（選用）Python 看板渲染伺服器 `server.py` 與設定檔 `config.json`（適合擴充 Google 行事曆 `.ics` 與 Home Assistant）
- `backups/`、`images/`、`apks/`、`tools/`：本地工作目錄（已加入 `.gitignore`，不會上傳至 GitHub）

---

## 從頭重現步驟（其他 E60QP2 玩家參考）

### 1. 環境準備（Linux）
- 安裝 `adb` 與 `fastboot`（Android Platform-Tools），並設定 Netronix / Google USB udev 規則（`1f85` 與 `18d1`）：
  ```bash
  echo 'SUBSYSTEM=="usb", ATTR{idVendor}=="1f85", MODE="0666", GROUP="plugdev"' | sudo tee /etc/udev/rules.d/51-readmoo-netronix.rules
  sudo udevadm control --reload-rules && sudo udevadm trigger
  ```
- 若要自行編譯 `eink_dash_app/`，需安裝 JDK 與 Android SDK（含 `build-tools` 與 `platforms/android-*`），設定 `ANDROID_SDK_ROOT` 或置於 `$HOME/Android/Sdk`。

### 2. 進入 Fastboot 並先用 RAM 備份原廠分區（零寫入）
1. 將電子書完全關機並接上電腦 USB。
2. 先在電腦執行等待指令（可視需要用 `python3 usb_probe.py` 觀察短暫視窗）：
   ```bash
   mkdir -p backups images apks
   # 從 Ryogo-X/tolino_ntx_6sl_twrp 下載適用於 ntx_6sl 的 twrp.img 放到 images/
   fastboot boot images/twrp-ntx_6sl-3.3.1.v2.img
   ```
3. 看到 `< waiting for any device >` 後，**按住正面首頁鍵＋底部電源鍵**進入 Fastboot（`18d1:0d02`）。
4. 進入純記憶體 TWRP 後，透過 ADB 備份原廠關鍵分區：
   ```bash
   adb exec-out "dd if=/dev/block/mmcblk0p1 bs=4096 2>/dev/null" > backups/mmcblk0p1_boot.img
   adb exec-out "dd if=/dev/block/mmcblk0p2 bs=4096 count=1536 2>/dev/null" > backups/mmcblk0p2_recovery.img
   adb exec-out "dd if=/dev/block/mmcblk0p8 bs=4096 2>/dev/null" > backups/mmcblk0p8_vendor.img
   adb exec-out "dd if=/dev/block/mmcblk0p9 bs=4096 2>/dev/null" > backups/mmcblk0p9_misc.img
   adb exec-out "dd if=/dev/block/mmcblk0 bs=4096 count=256 2>/dev/null" > backups/mmcblk0_first1mb.img
   ```

### 3. 製作並測試開啟 ADB 的 `boot.img`
1. 以相對路徑產生保留原廠核心、開啟 `mass_storage,adb` 的映像檔：
   ```bash
   python3 build_adb_bootimg.py
   ```
   （預設讀取 `backups/mmcblk0p1_boot.img`，輸出 `images/readmoo_e60qp2_adb_boot.img`，亦可用 `--input` / `--output` 指定路徑。）
2. 先用 **RAM 免刷寫方式** 試開機並確認 `adb devices` 可連線：
   ```bash
   fastboot boot images/readmoo_e60qp2_adb_boot.img
   ```
3. 確認正常開進讀墨系統且 `adb devices` 顯示 `device` 後，若希望永久保留 ADB，可再進 Fastboot 刷入（隨時可用原廠備份還原）：
   ```bash
   fastboot flash boot images/readmoo_e60qp2_adb_boot.img
   fastboot reboot
   ```

### 4. 編譯電子紙看板 App 與安裝 KOReader
```bash
# 編譯 e-ink 看板 APK（自動偵測 Android SDK，缺少 ecj.jar 時會自動下載）
bash eink_dash_app/build_apk.sh

# 安裝電子紙看板與 KOReader（請自行從 koreader/koreader Releases 下載 ARM 版 APK）
adb install -r apks/eink-dashboard.apk
adb install -r apks/koreader-android-arm-v*.apk
```

---

## 日常使用方式

### 1. 獨立直連模式（預設，不需開電腦／不需區網伺服器）
- `eink-dashboard.apk`（v2.2.0）內建 **獨立直連模式**：電子書只要連上**手機熱點或任何 Wi-Fi**，就會直接向 Open-Meteo 抓取 **一週天氣預測（未來 7 日高低溫與降雨機率，預設員林）** 以及 **四格即時天氣與今明預報（預設南投、員林、台中、台南）**，在裝置端以原生 Canvas 繪製高對比 `1072 × 1448` 電子紙看板。
- 輕觸螢幕選單的 **「城市設定（一週預報 / 四格城市）」**，即可直接從台灣各縣市清單切換一週預報城市與四個氣溫卡片城市，也支援自訂城市名稱與經緯度。
- 為延長電子紙裝置電池續航力，已移除每分鐘刷新時鐘的設計，畫面僅於資料更新或開啟頁面時重繪；即使暫時斷開手機熱點，畫面也會保留上次快取的天氣資料。
- 預設每 **60 分鐘** 自動連網更新天氣（可於「看板設定」調整更新分鐘數，並可切換是否保持螢幕常亮）。

### 2. 在電子書上操作
- **輕觸電子紙看板螢幕任意位置** → 開啟控制選單：
  - 立即刷新天氣 / 看板
  - **城市設定**（自由切換一週預報城市與四格看板城市，支援自訂經緯度）
  - **Wi-Fi / 手機熱點設定**
  - 開啟 **Readmoo 讀墨書櫃**（原本買的書完全保留）
  - 開啟 **KOReader**（支援 EPUB / PDF 重排、無線傳書、OPDS）
  - 開啟系統桌面（`Launcher2`）
  - 一鍵切換「獨立直連模式」↔「區網伺服器 PNG 模式」
  - **看板設定**（更新間隔、螢幕常亮、自訂伺服器網址）
  - **Android 系統設定**
- 按下機身正面**實體首頁鍵**時，可選擇「E-Ink 看板」、「Readmoo」或「Launcher2」。

### 3. （選用）區網伺服器 PNG 模式（進階擴充：行事曆 / Home Assistant）
若想在同一個 App 裡顯示 Google 行事曆 `.ics` 或 Home Assistant 感測器，可在電腦啟動：
```bash
python3 dashboard_server/server.py
```
設定檔位於 `dashboard_server/config.json`，並在電子書選單中切換為「區網伺服器 PNG 模式」、填入電腦區網 IP（如 `http://<你的電腦IP>:8099/dashboard.png`）即可。

---

## 還原原廠 `boot.img`

若需恢復成原廠未開啟 ADB 的開機狀態，進入 Fastboot 後執行：
```bash
fastboot flash boot backups/mmcblk0p1_boot.img
fastboot reboot
```
