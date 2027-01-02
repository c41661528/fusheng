# Florics（Android）

本機音樂播放器，原名「聲境 · 手機版」，1.1.0 起叫「浮聲」，1.3.1 起改名 Florics。三頁左右滑：**音樂庫**、**播放**、**分析**。深色風格，主題色和分析圖表色可以自己選。

**要再改名：** 使用者看得到的名字只寫在 `app/src/main/res/values/strings.xml` 的 `app_name`；APK 檔名是 `build.ps1` 開頭的 `$ApkName` 和 `build.sh` 開頭的 `APK_NAME`。Discord 狀態的名字也讀 `app_name`；圖片代號 `fusheng` 要和 Developer Portal 上的一致，不用跟著改。套件名稱 `tw.colin.shengjing` 和 `keystore/debug.jks` 不能動，不然就不能覆蓋安裝，設定也不會留著。

## 功能

- **播放**：大封面，下面是正在唱的那句歌詞；上方「歌曲｜歌詞」切換成整頁歌詞（點封面或那句歌詞也可以，會記住上次看哪個）。背景用封面的顏色調出很暗的底色。ⓘ 或歌名打開歌曲資訊。⋮ 裡有 App 音量、歌詞時間（一次 0.5 秒）、手動／自動搜尋歌詞、歌詞來源、歌詞設定、顏色設定。
- **播放引擎**：自己用 MediaExtractor + MediaCodec 解碼、AudioTrack 以檔案原本的採樣率、32 bit 浮點送出（24 bit FLAC 不會先被砍成 16 bit）。支援手機能解的格式（FLAC、WAV、AIFF、MP3、AAC/ALAC、Ogg、Opus…）。背景播放、通知列和藍牙耳機按鍵控制、拔耳機自動暫停、來電／導航語音時讓路。循環（關／全部／單曲）、隨機。記得上次播到哪。
- **音樂庫**：讀手機的媒體庫（MediaStore）。專輯（封面牆）、資料夾、全部歌曲三種看法；專輯和資料夾點進去才列歌。全部歌曲可以依歌名、歌手、專輯順序（專輯名 → 碟片 → 曲目）、檔案名稱（數字照大小排，2 在 10 前面）或加入時間排。搜尋找全部歌曲的歌名／歌手／專輯／檔名。長按或 ⋮ 有歌曲資訊、前往專輯、前往資料夾。長清單右側有可以拖的捲動把手，會顯示目前的字首。
- **桌面小工具**：封面在上、下緣漸層成從封面取的深色，歌名和歌手疊在上面，下面是上一首／播放暫停／下一首。拉寬時封面改在左邊。點封面開 App。App 沒開著時按播放，會接著上次的歌和位置播。資料存在 App 自己的資料夾（`widget_cover.jpg` 和 `widget` 設定檔），重開機後不用先開 App 也顯示得出來。
- **歌詞**：先用檔案自己的歌詞（FLAC/Ogg 的 LYRICS、MP3 的 USLT/SYLT、M4A 的 ©lyr、同資料夾同名 .lrc），沒有才上網。上網這段是懸浮歌詞 1.7.1 的 `core/` 原封不動搬過來（網易雲 → QQ音樂 → 酷狗 → LRCLIB、同名不同歌手不收、純文字歌詞估時間、逐字填色、翻譯／羅馬音對齊、快取、本曲時間偏移），兩個 App 抓到的結果一致。點一句跳到那裡。
- **Discord 狀態**：在 Discord 個人資料顯示正在聽的歌（手機要裝 Discord 並登入，⋮ 可以關）。封面依序用：檔案裡的封面、iTunes 查到的、App 圖示。要用檔案裡的封面，先在自己的私人頻道建立 webhook，把連結貼到「⋮ → Discord 用檔案裡的封面」；沒有連結就不會上傳。同一張圖只傳一次（縮成 512 px 的 JPEG，檔名固定是 cover.jpg），網址快過期時從原本那則訊息拿新的。1.4.0 把 cdn.discordapp.com 的連結原樣給 Discord，狀態上的封面是一塊空白；現在預設寫成 `mp:attachments/…`，同一個選單裡可以改成 `https://media.discordapp.net/…`，改了會馬上更新正在播的歌。有連結的人都能在那個頻道發文，所以連結只存在 App 的私有設定裡，不進記錄檔，也不跟著備份。
- **投放（DLNA）**：播放頁右上角的投放按鈕列出同一個 Wi-Fi 上的 DLNA 電視、喇叭，和開著 Florics 的電腦。選一台，正在播的歌就從同一個位置改由它播，手機不出聲、變成遙控器；選「這支手機」換回來。播放、暫停、拖時間條、上下首、佇列、循環、隨機和音量（裝置自己的音量，手機音量鍵也可以）都作用在裝置上，從通知、鎖定畫面、耳機按鍵、桌面小工具操作也一樣。歌詞、時間條和 Discord 狀態跟著裝置回報的位置走。一首播完自動接下一首，中間會停頓一下。裝置收得下原本的檔案就原檔送出；收不下就在手機上解碼成 WAV／PCM，裝置需要時才降採樣率或位元深度，歌曲資訊會寫明。有人用電視自己的遙控器停掉，Florics 也跟著停；裝置或 Wi-Fi 不見了，就回到手機、停在當時的位置，不會突然從手機放出來。投放時不顯示即時頻譜和聲場，整首抽樣照常可用。
- **分析 · 頻譜**：採樣率（檔案＝直接讀檔頭：FLAC STREAMINFO、WAV/RF64、AIFF、MP3、Ogg Opus/Vorbis，M4A 交給系統解析；裝置＝系統輸出採樣率、播放器送出的格式、輸出裝置，會說明有沒有被重新取樣）、即時頻譜（0 – 奈奎斯特頻率、-100 ~ 0 dB）、時間頻譜圖（最近約 30 秒）。
- **分析 · 聲場**：播放中直接拿正在播的左右聲道 PCM 算（不是 Android 的 Visualizer）。極座標相位分布（上＝同相、左右＝單邊、下＝反相）、相關度表、左右相關度、側向能量占比、左右能量平衡、L/R dBFS、相關度隨時間（600 格，點或左右拖跳轉、跳到最低相關處、平均／最低／負相關占比）。「整首抽樣」在背景把整首每格各解碼一小段來算，不影響播放。

## Windows 版

在 [Releases](https://github.com/c41661528/fusheng/releases/tag/windows-v1.1.0) 下載 `Florics-Windows-1.1.0.zip`，解壓縮後執行 `Florics.exe`，不用安裝別的東西（Windows 10／11，64 位元）。第一次打開先選放音樂的資料夾；Florics 只會讀取，不會更動裡面的檔案。

- 三欄：左邊音樂庫（專輯、資料夾、歌曲、佇列、搜尋），中間封面、播放控制和分析，右邊同步歌詞。左右兩欄可以收起來，也可以拖邊界調寬度。
- **接收投放**：程式開著時，這台電腦就是同一個家用網路上的 DLNA 播放器。手機版 1.5.0 以上按投放按鈕，選「Florics（電腦名稱）」，歌就從電腦放出來，電腦上照樣有封面、同步歌詞和分析；播放、暫停、拖時間條和音量兩邊都能操作，換歌在手機上換。電腦自己的佇列不會動，手機換回「這支手機」後，電腦回到原本的歌、停著。別的 DLNA App 也可以投放。在電腦上點自己的歌，手機那邊就會暫停。
- **用 Tailscale 投放**：Tailscale 不傳送搜尋裝置的訊息，所以要輸入位址。手機版 1.6.0 以上在「播放到」清單選「用位址加入電腦…」，輸入電腦的 Tailscale 位址（電腦版右上角的選單裡有）或電腦名稱，之後會留在清單裡。兩邊的 Tailscale 都要連上，電腦上的 Florics 要開著。不在家也能用，歌會走手機的行動數據，無損檔一首可能有幾十 MB。
- 第一次打開時 Windows 防火牆會問要不要允許，要允許才收得到；家裡的網路在 Windows 如果設成「公用」，也要允許公用網路。不想讓別人投放，可以在右上角的選單關掉「接收手機投放的歌」。
- 歌詞引擎、分析、檔頭解析、檔名排序、找封面和上傳封面直接用 `app/` 裡同一份原始碼，所以結果和手機版一樣。`windows/src` 只有介面和 Windows 的部分：FFmpeg 解碼、WASAPI 輸出（32 bit 浮點、檔案原本的採樣率）、媒體鍵、Discord。
- 設定、歌詞快取和封面縮圖在 `%APPDATA%\Florics`。Discord webhook 連結用 Windows 帳號加密後存在那裡。
- 電腦版 Discord 不收 `mp:attachments/…`，也會把自家圖片網址的簽章切掉，所以這裡改寫成 `https://cdn.discordapp.com:443/…`。
- 編譯：`windows/build.ps1`（PowerShell 7、JDK 17）。它會下載 FFmpeg（LGPL 版）、JNA 和 android-json 並核對 SHA-256，跑測試，再用 jpackage 包成 zip。第三方授權在 `windows/licenses`。

## 權限

- 讀取音樂（必要）、通知（播放控制列）、網路（抓歌詞、投放）。
- Wi-Fi 狀態、接收多點傳送：只用來找 DLNA 裝置，不會跳出詢問。多點傳送只在裝置清單搜尋時打開。
- 讀同資料夾的 `.lrc`：Android 11 起 App 只能讀音樂檔本身，要讀 .lrc 得在「播放頁 ⋮ → 歌詞設定 → 讀取同資料夾的 .lrc 檔」開「所有檔案存取權」。不開也行，只是改用內嵌歌詞或網路歌詞。

## 編譯

和懸浮歌詞一樣不用 Gradle：`./build.sh`（aapt2 → javac → dx → zipalign → apksigner，最後跑 JVM 測試）。
需要的工具寫在 build.sh 開頭；javac 用的 API 35 類別可以是正式的 android.jar，或 Maven Central 上 Robolectric 的 `android-all:15-robolectric-*` jar。
簽章金鑰不放在這個 repo 裡：編譯前先把自己的金鑰檔放到 `keystore/debug.jks`（或用環境變數 `KEYSTORE`、`KS_PASS`、`KEY_ALIAS` 指定）。新版要用和舊版同一把金鑰簽，才能直接覆蓋安裝。

## 測試

- `tools/jvmtest/`：懸浮歌詞原本的核心測試（437 項）＋播放器的頻譜、相關度、相位、PCM 轉換、檔頭與內嵌歌詞解析、檔名排序、小工具取色、Discord 狀態和封面（331 項）＋投放（276 項：找裝置、輸入的位址、奇怪或壞掉的回答、播放／暫停／跳轉／播完／下一首、Range 要求、不支援的格式、播到一半消失的裝置），`build.sh` 會自動跑。
- `tools/fakedevice/`：假的 DLNA 裝置，只在 127.0.0.1 上，給上面和下面的測試用，不會進 App。
- `tools/robotest/`：用 Robolectric 在電腦上把每一頁、每個選單實際畫出來（一般、別的主題色、很暗的主題色、小螢幕＋大字、橫式、575 首、Android 8／10、桌面小工具的各種尺寸和封面），並模擬手指滑動、拖曳、返回鍵，以及小工具的按鍵（App 有開、沒開、沒權限、通話中），也讓整個播放器投放到假裝置上。用法見裡面的 README.txt（`androidx/test` 底下是為了在連不到 Google Maven 的環境跑而寫的最小替身，不會進 App）。

## 程式結構

```
app/src/main/java/tw/colin/
  floatlyrics/core/        懸浮歌詞 1.7.1 的歌詞引擎（未修改）
  shengjing/
    MainActivity.java      外框：底部導覽、迷你播放列、播放頁的 ⋮ 選單、歌詞搜尋
    LibraryPage.java       音樂庫頁
    NowPage.java           播放頁（自己排版：封面吃剩下的空間，寬螢幕改左右兩欄）
    AnalysisPage.java      分析頁（頻譜／聲場）
    ArtLoader.java         清單封面：背景載入、快取
    ColorSettingsDialog.java / TrackInfoDialog.java / Dialogs.java
    PlayerWidget.java      桌面小工具的畫面和按鍵；WidgetState（存起來的歌和封面）、WidgetColors（從封面取色）
    NaturalOrder.java      檔名排序
    PlayerService.java     播放佇列、MediaSession、通知、音訊焦點、整首分析
    LyricsController.java  本機歌詞優先，再接懸浮歌詞引擎（接法同 LyricService）
    Library.java / Song.java  媒體庫
    CastSheet.java         「播放到」清單；CastFinder（清單開著時搜尋）、CastTyped（用位址加入的電腦）、CastLan（綁在 Wi-Fi 或 Tailscale 上的連線）、Caster（投放中的連線、喚醒鎖、Wi-Fi 鎖）
    cast/                  DLNA 本身，不含 Android 類別：Ssdp、Renderer、Control、MediaServer、CastPlan（用什麼格式送）、CastPlayer、PositionClock
    audio/                 AudioEngine（解碼＋AudioTrack）、SongPcm（投放轉檔用的解碼）、PcmRing、PcmConvert
    analysis/              FFT、頻譜、相關度／相位、播放中分析、整首抽樣分析
    meta/                  檔頭解析（AudioFileInfo）、內嵌歌詞（TagLyrics）
    ui/                    選單（Sheet）、分頁、封面、背景、捲動把手、歌詞、各種圖表
```

## 投放的安全

Windows 版接收投放時：只聽家用網路的位址，有 Tailscale 時也聽這台電腦的 Tailscale 位址（同一個開關管）；家用網路那邊只理會家用網路上的裝置，Tailscale 那邊只理會 Tailscale 上的裝置，瀏覽器裡的網頁不能操作它；歌只從同一個網路上的 IPv4 位址拿，不跟著轉址，有大小限制。歌先由程式自己抓到暫存檔，FFmpeg 只能從程式內部的位址讀它，也只能用列出的音樂格式，所以播放清單之類的檔案不能把它帶到別的檔案或網站。暫存檔換歌或關閉時刪除。同一個家用網路上的任何人，和 Tailscale 上連得到這台電腦的裝置，都可以投放，不想要就關掉。投放過來的歌不會顯示在電腦的 Discord 狀態上（手機自己會顯示）。

手機版投放時：

- DLNA 只有沒加密的 http。App 沒有放寬 Android 的明文限制（沒有 `usesCleartextTraffic` 或 `networkSecurityConfig`）：`cast/LanHttp` 自己用 socket 連，只連 IPv4 數字位址、不跟轉址，其他網路連線照舊只能用 https。
- 送歌的伺服器只在投放時開，只聽手機的 Wi-Fi 位址（投放到 Tailscale 上的電腦時改聽手機的 Tailscale 位址，不會聽行動網路的位址），只給正在投放的歌和它的封面，路徑是 128 位元的亂數；其他檔案要不到。同一個 Wi-Fi 上拿得到那個網址的人，在那首歌播放時聽得到它。
- 裝置送來的東西一律當作不可信：XML 不收 DOCTYPE，大小、深度和時間都有上限；服務網址必須在裝置自己的位址上。
