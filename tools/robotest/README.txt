在電腦上把畫面實際畫出來、並模擬手指操作的測試（Robolectric）。
1. 先跑 ../../build.sh，再把 build/classes 打包成 app-classes.jar，並加入 build/test 裡的 tw/colin/shengjing/cast/FakeRenderer*.class（假的 DLNA 裝置）。
2. 建立 src/test/resources/com/android/tools/test_config.properties：
     android_merged_manifest=<專案>/build/AndroidManifest.xml
     android_resource_apk=<專案>/build/base.apk
     android_merged_assets=<專案>/app/src/main/assets
     android_custom_package=tw.colin.shengjing
3. pom.xml 裡兩個 systemPath 改成你的路徑後執行 mvn test。
   ScreensTest 把每一頁和主要狀態畫到 shots/（一般、別的主題色、很暗的主題色、小螢幕＋大字、橫式）；
   WidgetLookTest 畫桌面小工具（各種尺寸、封面、長歌名）；WidgetTest 檢查它跟著播放器變、App 沒開時的按鍵、圖片大小上限；
   SortTest 檢查依檔案名稱和依專輯順序；
   CastServiceTest 讓播放器投放到假裝置：移過去、各種按鍵、自動下一首、裝置或 Wi-Fi 不見、換回手機、轉檔；
   ScreensCastTest 畫投放按鈕、裝置清單（尋找中、沒找到、找到、投放中）和投放時的各頁；
   TouchTest 檢查滑頁、歌詞、時間條、返回鍵、選單有沒有照預期反應。
