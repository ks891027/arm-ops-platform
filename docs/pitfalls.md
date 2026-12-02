# 陷阱與修正紀錄

本文件記錄程式審查中發現的缺陷：現象、根本原因、修正方式，以及防止再犯的測試。
第二部分列出已知但刻意保留的設計取捨。

每一則的格式：

- **現象**：使用者或維運人員會看到什麼。
- **原因**：程式哪裡錯、為什麼會錯。
- **修正**：改了什麼，以及為什麼這樣改。
- **測試**：哪個測試會在問題重現時失敗。

---

## 一、已修正的缺陷

### 1. 積木 id 含 `#` 時，執行標示與錯誤提示失效

- **現象**：執行中的積木沒有高亮；程式失敗時，錯誤沒有標在積木上。約兩成的積木會發生。
- **原因**：
  - 前端把 `if / else if` 拆成巢狀 `if`。第 i 個分支的 id 寫成 `<積木 id>#<i>`，回來時用 `split("#")[0]` 取回原 id。
  - 但 Blockly 產生 id 的字元集是 ``!#$%()*+,-./:;=?@[]^_`{|}~`` 加英數字，本身就包含 `#`。
  - 原 id 裡有 `#` 時會被截斷，`getBlockById` 找不到積木。
- **修正**：分隔符號改成空白，因為 Blockly 的字元集沒有空白。切割邏輯集中在 `sourceBlockId()`（`frontend/src/blocks.ts`），所有使用處都改呼叫它。
- **教訓**：用字串拼接組合識別碼時，分隔符號必須是原字元集「保證不會出現」的字元。要去查產生器的字元集，不能用「看起來不常見」來判斷。
- **測試**：`npm run build`（型別檢查）。

### 2. 含迴圈的 URDF 讓解析無限迴圈

- **現象**：上傳特定 URDF 後請求卡住，或後端、模擬器的記憶體持續上升。
- **原因**：
  - 驗證只確認「恰好一個 root」和「每個 link 最多一個 parent」。
  - 「正常的樹 + 一個與 root 分離的環（a → b → a）」能通過這兩項檢查。
  - `chain()`、`armJoints()`、`guessTip()` 沿 parent 或 child 走訪時沒有 visited 保護，會在環上一直走。如果 `robot.yaml` 把 base 或 tip 指到環內，就會觸發。
- **修正**：
  - 後端 `UrdfParser.validate()` 與 sim-runtime `UrdfModel._check_tree()` 都從 root 做一次走訪，要求每個 link 都能到達。
  - 「單一 parent + 全部可達」就保證是一棵樹，之後的走訪一定會結束。
  - sim-runtime 另外拒絕指向不存在 link 的 joint，以及缺少 `<parent>` 或 `<child>` 的 joint。
- **教訓**：驗證圖結構要用「可達性」，不能只數入度與 root 數。在入口驗證一次，後面的程式就能安心假設輸入是樹。
- **測試**：
  - `UrdfParserTest.aLoopDetachedFromTheRootIsRejected`
  - `tests/test_urdf_model.py`：兩個 parent、分離的環、不存在的 link

### 3. 取消不一定停得下手臂

- **現象**：按下取消後狀態顯示 `failed:cancelled`，但手臂把整段軌跡跑完。這時新的動作也可以送出，與舊軌跡疊加。
- **原因**：
  - `execute` 送出 goal 後，要等 goal response 回來才有 `goal_handle`。
  - 這段時間內收到 cancel，`goal_handle` 是 `None`，什麼都不會取消。
  - 之後 goal response 抵達，程式只比對 motion id，照樣訂閱結果，軌跡就完整執行。
- **修正**（`sim-runtime/sim_runtime/bridge.py`）：
  - `_on_goal_response` 先確認這個 motion 仍是 `executing`。如果已被取消或急停，立刻取消剛被接受的 goal。
  - 取消與急停時另外發布 `/trajectory_execution_event: "stop"`。move_group 的 TrajectoryExecutionManager 收到後會直接停止控制器，不依賴 ExecuteTrajectory action 的 cancel 實作。
- **教訓**：非同步請求的「取消」要處理「請求還沒被接受」的時間窗。狀態欄位改了，不代表實體動作停了。
- **測試**：`tests/test_bridge.py`：取消已接受的 goal、goal 被接受前就取消
- **實測**（demo-6dof，速度 0.1）：執行 1 秒後取消，修正前手臂在之後 2 秒內又轉了 0.40 rad；修正後立刻停止（0 rad）。

### 4. 取消會解除已鎖定的急停

- **現象**：先急停，再按取消，手臂不需要 `clear` 就能再次移動。
- **原因**：`self.latched_stop = state == "stop"`。收到 cancel 時這個式子是 `False`，把急停的鎖定覆蓋掉了。
- **修正**：
  - 急停只會「設定」鎖定。
  - 取消時，如果鎖定還在，狀態維持 `failed:emergency_stop`。
  - 只有 `{"action": "clear"}` 能解除鎖定。
- **教訓**：安全相關的鎖定狀態只能由明確的解除動作改回，不要讓其他指令用賦值「順便」覆寫。
- **測試**：`tests/test_bridge.py`：急停後取消，仍拒絕 plan（409）；`clear` 才解除
- **實測**：修正前，急停後再取消，狀態變成 `failed:cancelled`，plan 回 200；修正後維持 `failed:emergency_stop`，plan 回 409。

### 5. 模型載入的競態與殘留資料夾

- **現象**：
  - 連續上傳兩次模型，偶爾同時有兩個 MoveIt 在跑，舊的那個沒有程序管理它。
  - 正常載入途中如果收到一個缺檔的 bundle，狀態永遠停在 `loading`。
  - `/tmp/armops-sim` 下的 `model-N`、`config-N` 只增不減。
- **原因**：
  - `_load` 沒有互斥鎖：兩個執行緒可能各自 `_stop_stack` 再 `_start_stack`，後者覆蓋 `self.process`。
  - 缺檔的 bundle 在檔案檢查**之前**就把 `generation` 加一。進行中的載入看到 generation 變了就默默結束，而新的這個又回 400、根本沒有啟動。
  - 等待 MoveIt 就緒之後沒有再確認 generation，被取代的載入仍可能回報 ready。
  - 舊的資料夾從未刪除。
- **修正**（`sim-runtime/sim_runtime/runtime.py`）：
  - bundle 先解壓到暫存資料夾並驗證，成功後才取得 generation，再改名為 `model-N`。
  - `load_lock` 讓同一時間只有一個載入。
  - 回報 ready 前在鎖內再確認 generation。
  - 每次載入時刪除比目前 generation 舊的資料夾。
- **教訓**：有副作用的編號（generation、版本）要在輸入驗證**之後**才遞增。「檢查後再寫入」需要在同一把鎖內完成。
- **測試**：`tests/test_runtime.py`：壞 bundle 不取得 generation、被取代的載入不回報 ready、舊資料夾被清除

### 6. 空迴圈繞過步數上限；NaN 繞過範圍檢查

- **現象**：
  - `repeat 100000 { repeat 100000 {} }` 讓後端一個執行緒忙上很久，也無法取消。
  - 速度、等待、重複次數填文字 `NaN` 可以通過檢查。
- **原因**：
  - 步數只在「執行一個敘述」時累加，迴圈每一輪本身不計。內層迴圈本體是空的，一億次迭代只算約十萬步。
  - 計數迴圈從 `1e20` 開始時，`v += 1` 不會改變 `v`，所以永遠不會結束。
  - `Double.parseDouble("NaN")` 合法，而 NaN 與任何數比較都是 `false`，所以 `x < 0 || x > 100` 擋不住它。`"Infinity"`、`"1e999"` 則會變成無限大。
- **修正**（`ProgramInterpreter`）：
  - 抽出 `tick()`。每個敘述與每一輪迴圈都會計一步，同時讓 host 檢查取消。
  - 所有數值轉換都要求 `Double.isFinite`。
  - 步數上限維持 200,000（見 `docs/simulation.md`）。
- **教訓**：CPU 預算要算在「迴圈的每一輪」，不能只算在「敘述」上。浮點數的範圍檢查必須先排除 NaN 與無限大。
- **測試**：`ProgramInterpreterTest`：
  - `emptyNestedLoopsStillUseUpSteps`
  - `countLoopThatCannotAdvanceIsStopped`
  - `textThatIsNotAFiniteNumberIsRejected`

### 7. 規劃逾時與重送

- **現象**：較複雜的移動偶爾失敗並顯示連線錯誤，但模擬器端其實仍在規劃。同一個動作被規劃兩次。
- **原因**：
  - 後端對模擬器的 read timeout 是 5 秒，而模擬器的規劃最多可等 15 秒，另外還有 IK 的時間。
  - 逾時被當成連線錯誤，`retryOnce` 把 `/api/plan` 再送一次。兩次規劃並行，互相覆蓋 preview。
- **修正**（`SimRuntimeGateway`）：
  - `/api/plan` 改用長 timeout 的 client。
  - `retryOnce` 只在連線本身失敗時重試，例如連線池中已被對方關閉的 keep-alive 連線。read timeout 不重試，因為對方已收到請求、可能仍在處理。
- **教訓**：重試只適用於「請求沒有送達」的情況。「送達但還沒回覆」不能重試，即使是看起來安全的請求也一樣。client 的 timeout 要大於服務端最長的處理時間。
- **測試**：`SimRuntimeWireFormatTest`：
  - `aSlowPlanIsWaitedForAndSentOnlyOnce`（規劃 6 秒）
  - `aReadTimeoutIsNotRetried`

### 8. 重新載入與接管模擬器的競態

- **現象**：極少數情況下，一支手臂的模型被推送到另一支手臂正在使用的模擬器。
- **原因**：
  - `start`、`stop` 是 `synchronized`，`reload` 卻不是。
  - `reload` 讀出 robot 的 baseUrl 後、推送前，另一個請求可能透過 LRU 接管把同一個模擬器分配給別的手臂。
  - `recoverIfUnloaded` 的節流用 `get` 判斷再 `put`，兩個輪詢可能同時排入重推。
- **修正**（`SimulationService`）：
  - `reload` 與 `start`、`stop` 共用同一把鎖。
  - 節流改用 `ConcurrentHashMap.compute`，在一個步驟內完成判斷與更新。
- **教訓**：保護同一份共享資源的所有操作都要用同一把鎖，漏掉一個方法就等於沒鎖。「讀、判斷、寫」要原子化。
- **限制**：這是 JVM 內的鎖，只在單一後端副本下有效（見下方「設計取捨」）。

### 9. 輪詢狀態遇到 4xx 時沒有送取消

- **現象**：任務已標記 FAILED，手臂卻還在移動。
- **原因**：
  - 任務執行器等待動作完成時，只攔截 `RobotUnreachableException`（失聯）。
  - 4xx 會轉成 `RobotCommandRejectedException`，直接落到「機器人拒絕命令、手臂沒動」的分支，所以不送取消。
  - 但這時動作已經在執行中。
- **修正**：在等待迴圈中把 4xx 轉成「結果不確定」的 `MotionFailedException`，沿用「先盡力取消、再結束任務」的流程。規劃階段被拒絕時仍然不送取消。
- **教訓**：同一種例外在不同階段代表不同意義。「命令被拒絕」只在送出命令的那一刻代表「手臂沒動」。
- **測試**：`ArmOpsIntegrationTest.aRefusedStatusReadMidMoveFailsTheRunAndSendsCancel`

### 10. 姿態名稱前後空白；建立後 `createdAt` 為 null

- **現象**：
  - 已有 `Home` 時建立 ` Home `，回應是資料庫錯誤（由唯一鍵擋下），而不是清楚的「名稱已存在」。
  - 建立姿態、場景、模型、執行紀錄等資料的回應裡，`createdAt` 是 `null`，重新查詢後才有值。
- **原因**：
  - 重複檢查用的是原始名稱，存檔時才 `trim()`，檢查和寫入用了不同的值。
  - `created_at` 由資料庫預設值產生，實體標成 `insertable = false`。Hibernate 寫入後不會把值讀回來。
- **修正**：
  - `PoseService.save` 一開始就 `trim()`，檢查與寫入使用同一個值。
  - 會回傳給前端的實體在 `createdAt` 加上 Hibernate `@Generated`，寫入後讀回資料庫產生的值。
  - 只寫不讀的日誌類實體（稽核、執行日誌、事件）不需要，以免每次寫入多一次查詢。
- **測試**：`ArmOpsIntegrationTest.aNewPoseComesBackWithItsCreationTimeAndATrimmedNameIsADuplicate`
- **備註**：名稱比較是否忽略大小寫，由資料庫的 collation 決定。MariaDB 預設忽略大小寫，查詢與唯一鍵的行為一致。

### 11. 物件儲存與資料庫不一致

- **現象**：
  - 刪除模型或場景時，如果資料庫交易最後回滾，資料列還在，檔案卻已經被刪除。
  - 物件儲存失敗時，模型與場景的 API 回傳 500。附件的 API 則回 502，兩邊不一致。
  - 場景上傳檔案時，如果資料庫寫入失敗，新檔案會留在儲存體中，沒有任何資料參照它。
- **原因**：
  - `removePrefix` 在 `@Transactional` 方法**內**執行。交易要等方法回傳後才 commit，所以刪檔一定早於 commit。
  - `StorageException` 的處理器寫在 `AttachmentController` 內，只對附件有效。
  - `uploadFile` 先寫入物件，再開資料庫交易，失敗時沒有補償。
- **修正**：
  - `ObjectStore.removeAfterCommit` / `removePrefixAfterCommit` 透過 `TransactionSynchronization.afterCommit` 延後到 commit 之後才刪除。
  - `StorageException` 的處理器移到 `GlobalExceptionHandler`，一律回 502。
  - 場景新增檔案時，如果資料庫寫入失敗，就刪除剛寫入的物件。
- **教訓**：
  - 跨兩個儲存系統（資料庫 + 物件儲存）沒有共同的交易。
  - 「刪除」放在 commit 之後：失敗時最多留下孤兒檔案，可以事後清理。
  - 「新增」失敗時要補償。
  - commit 之前就刪除是無法復原的錯誤。
- **限制**：同名**取代**檔案時會先覆蓋舊物件；如果資料庫寫入失敗，舊內容無法復原。要完全避免，需要改成帶版本的 key，由資料庫切換參照後再清理舊版。

### 12. Kubernetes 滾動更新時，執行中的任務被判定中斷

- **現象**：在 Kubernetes 更新後端版本時，正在執行的任務被標記為 `Interrupted: backend restarted`，但舊的 pod 仍在操作手臂。
- **原因**：
  - Deployment 預設是 RollingUpdate：新 pod 啟動時，舊 pod 還在運作。
  - 新 pod 啟動時的 `failInterruptedRuns` 會把所有執行中的任務標記為失敗，而且短時間內有兩個任務執行器。
- **修正**：`deploy/k8s/backend.yaml` 改用 `strategy: Recreate`，先停舊 pod 再啟動新的。
- **教訓**：「啟動時清理上一個行程留下的狀態」這種邏輯，前提是上一個行程已經結束。部署策略必須保證這個前提成立。

---

## 二、設計取捨（保留現狀，已知風險）

| 項目 | 現況 | 風險 | 若要改進 |
|---|---|---|---|
| 單一後端副本 | 即時狀態、任務執行器與第 8 則的鎖都在同一個 JVM 內 | 不能水平擴展 | 改用分散式鎖或資料庫鎖，並把執行器獨立成 worker |
| JWT 內含角色，有效 8 小時 | `role` 寫在 token 內，請求時不查資料庫 | 降級或停用帳號後，舊 token 在到期前仍然有效 | 縮短有效期 + refresh token，或每次請求查詢使用者狀態 |
| 開發用預設值 | 沒有設定時，`JWT_SECRET`、`ADMIN_PASSWORD` 有預設值 | 正式環境忘了設定就是已知密碼 | 正式部署一律以環境變數覆寫；可加啟動檢查，在 prod profile 拒絕預設值 |
| 遙測依序輪詢 | `TelemetryPoller` 一輪內逐一讀取每支手臂，每支最多 5 秒 | 多支手臂同時失聯時，一輪會拖長，其他手臂的狀態變舊 | 平行輪詢，或縮短狀態查詢的 timeout |
| 舊程式的分支 id | 第 1 則修正前儲存的編譯結果使用 `#` 分隔 | 重新儲存之前，`else if` 分支失敗時不會被標示 | 在編輯器中重新儲存一次即可 |
| 模擬器偶發 segfault | 曾觀察到一次 sim-runtime 容器以 exit 139 結束 | 原因在 ROS / MoveIt 的原生程式碼內，未能重現 | 在 compose 為模擬器加上 `restart: unless-stopped`。容器重啟後回報 `unloaded:`，後端會自動重推模型 |
