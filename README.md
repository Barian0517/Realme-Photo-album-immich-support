# Realme-Photo-album-immich-support

LSPosed 模組：將 ColorOS / realme UI 內建相簿（`com.coloros.gallery3d`）原本聯動 Google 相簿的 `GooglePhotosBackupApiClient` 雲端同步通道，直接嫁接至自架的 **Immich** 伺服器。

## 功能特色
* **免手動填 API Key**：透過同時 Hook 已登入的 Immich 官方客戶端（`app.alextran.immich`），自動取得伺服器網址與 Bearer Token。
* **按需載入（不佔用手機空間）**：僅同步 Immich 雲端照片索引與縮圖至內建相簿，點開大圖時才透過 `downloadFullFile` 按需下載原圖。
* **本地與雲端去重**：自動比對本地 `MediaStore` 檔名並填入 `media_store_ids`，避免同一張照片重複顯示。
* **自動備份**：監聽本地 `MediaStore` 新增照片/影片，支援 Wi-Fi 限制並自動上傳至 Immich。
* **安全零底層改動**：僅 Hook `com.coloros.gallery3d` 與 `app.alextran.immich` 兩個使用者空間 App，不修改系統分區、不 Hook `system_server`。

## 使用方式
1. 安裝編譯好的 APK（或透過 GitHub Actions 自動編譯）。
2. 在 **LSPosed** 啟用模組，作用域勾選：
   * `com.coloros.gallery3d`（相簿）
   * `app.alextran.immich`（Immich）
3. 開啟 **Immich Gallery Sync** App，點擊「從 Immich 客戶端同步登入憑證」，測試連線並儲存設定。
4. 強行停止並重新開啟內建相簿即可開始同步。
