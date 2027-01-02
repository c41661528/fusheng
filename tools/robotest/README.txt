在電腦上把畫面實際畫出來、並模擬手指操作的測試（Robolectric）。
1. 設定 ANDROID_JAR 為 Robolectric android-all 15 jar 的絕對路徑，安裝 JDK 17 和 Maven。
2. 在專案根目錄先跑 bash build.sh，再跑 bash tools/robotest/run.sh。
   run.sh 會建立測試需要的 app-classes.jar 和本機路徑設定。
   可以傳入 Maven 參數，例如 bash tools/robotest/run.sh -Dtest=TouchTest。

   ScreensTest 把每一頁和主要狀態畫到 shots/（一般、別的主題色、很暗的主題色、小螢幕＋大字、橫式）；
   WidgetLookTest 畫桌面小工具（各種尺寸、封面、長歌名）；WidgetTest 檢查它跟著播放器變、App 沒開時的按鍵、圖片大小上限；
   SortTest 檢查依檔案名稱和依專輯順序；
   TouchTest 檢查滑頁、歌詞、時間條、返回鍵、選單有沒有照預期反應。
