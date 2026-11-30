# 後端架構

本文件說明後端如何管理模擬器、取得手臂狀態、執行任務與處理錯誤。
程式碼路徑以 `backend/src/main/java/com/yang/armops/` 為根目錄；模擬器本身請見 [simulation.md](simulation.md)。

## 1. 系統架構

```
 瀏覽器 (React)                                          sim-runtime 容器（模擬器）
 ┌──────────────┐ REST /api/**   ┌───────────────────┐  HTTP JSON  ┌───────────────────────────┐
 │ 手臂 / 場景   │ ─────────────▶ │ Spring Boot       │ ──────────▶ │ bridge.py  :8090          │
 │ 任務 / 積木   │                │ SimulationService │             │  │ /plan_kinematic_path    │
 │ 執行紀錄      │ ◀───────────── │ TelemetryPoller   │ ◀────────── │  ▼ /execute_trajectory    │
 └──────────────┘ WebSocket/STOMP│ MissionExecutor   │  /api/state │ move_group + ros2_control │
                  /topic/**      │ ComparisonService │             │ （mock 硬體）              │
                                 └───────────────────┘             └───────────────────────────┘
                                   │       │       │                 × N（SIM_RUNTIMES）
                               MariaDB   MinIO  Prometheus
```

瀏覽器不直接存取模擬器，所有讀寫均經由後端，理由如下：

- **權限與稽核集中處理**：RBAC 與稽核日誌只在後端實作；模擬器本身不提供身分驗證。
- **模擬器負載固定**：無論連線的瀏覽器數量多寡，每個模擬器僅由後端的一個輪詢程序讀取。
- **資料與模擬器解耦**：手臂、場景、任務與紀錄保存在 MariaDB 與 MinIO，模擬器重啟不影響資料。

## 2. 資料模型

| 資料 | 資料表 | 說明 |
|---|---|---|
| 手臂（機型） | `robot_models` | 正規化後的 URDF、結構、模擬參數；原始檔存於 MinIO |
| 模擬器實例 | `robots` | 每個機型一筆；`base_url` 為目前佔用的模擬器（未模擬時為 NULL），`scene_id` 為載入的場景 |
| 場景 | `scenes` | 安裝位置、地板、物件（JSON）；模型檔存於 MinIO |
| 姿態 | `poses` | 所有手臂共用：關節角（任意軸數）、工具位置（場景座標）、來源手臂 |
| 任務 | `missions`、`mission_steps` | 積木程式（AST 與 Blockly workspace）或姿態序列 |
| 執行紀錄 | `mission_runs`、`run_logs` | 每次執行的狀態、場景、所屬比較與輸出訊息 |
| 多手臂比較 | `comparisons` | 任務、場景與各手臂的結果（JSON） |

資料庫結構以 Flyway 管理（`src/main/resources/db/migration/`）。

## 3. 模擬器通訊介面（`gateway/`）

```java
public interface RobotGateway {
    RobotSnapshot fetchState(RobotEndpoint robot);                    // 讀取狀態
    MoveHandle startMove(RobotEndpoint robot, MotionCommand command);  // 規劃並開始移動，立即返回
    void cancel(RobotEndpoint robot);                                  // 停止目前動作（不鎖定）
    void setIo(RobotEndpoint robot, String pin, int state);            // 數位輸出（夾爪）
    void loadModel(RobotEndpoint robot, byte[] bundleZip);             // 載入手臂與場景
    JsonNode samples(RobotEndpoint runtime);                           // 開源手臂清單
}
```

正式實作為 `SimRuntimeGateway`（HTTP JSON），測試使用記憶體內的 `FakeRobotGateway`。
所有模擬器通訊均經由此介面，若日後需支援其他模擬器或控制器，只需新增實作。

錯誤分類：

| 情況 | 轉換為 | 意義 |
|---|---|---|
| 4xx（409 忙碌、422 無法到達或碰撞） | `RobotCommandRejectedException` | 模擬器拒絕指令，訊息直接回傳使用者 |
| 5xx、逾時、無法連線 | `RobotUnreachableException` | 結果不確定 |

可重複執行的請求（讀取狀態、規劃、IO、取消）在連線錯誤時重試一次，以處理已被對方關閉的 keep-alive 連線；
`/api/execute` 不重試，以免同一動作被執行兩次。載入模型在模擬器啟動期間最多重試三次。

## 4. 模擬器排程（`models/SimulationService.java`）

模擬器數量有限（docker compose 預設 2 個），手臂數量不限。`start(modelId, sceneId)` 的行為：

1. 該手臂已在模擬且場景相同：不做任何處理。
2. 該手臂已在模擬但場景不同：重新載入；若手臂正在執行任務則拒絕。
3. 該手臂未在模擬：優先使用閒置的模擬器；若無，則停止**最久未使用且沒有執行中任務**的手臂並接手其模擬器。
4. 將 URDF、mesh、模擬參數、場景物件與場景模型打包為 zip，以 `POST /api/model` 載入模擬器。

`start` 以 `synchronized` 序列化（後端為單一副本），避免兩個請求取得同一個模擬器。
模擬器重啟後回報 `unloaded:`，輪詢程序偵測後自動重新載入（每支手臂每 30 秒至多一次）。

## 5. 狀態輪詢（`telemetry/TelemetryPoller.java`）

每 500 ms 對每個模擬中的手臂呼叫 `fetchState`：

1. **狀態轉換時寫入 `robot_events`**（例如 `executing:lin → failed:cancelled`）。先寫入資料庫，再更新記憶體。
2. **更新記憶體中的最新狀態**（`RobotStateRegistry`）。此資料更新頻繁且僅最新值有意義，因此不寫入資料庫。
3. **推播至 WebSocket** `/topic/robots/{id}`，前端 3D 檢視即時更新。

`arm_status` 格式為 `state:detail`，由 `gateway/ArmStatus.java` 解析：`executing`、`loading` 視為忙碌；
`unloaded` 或 `failed:model_error` 表示沒有可用的模型。

## 6. 任務執行（`missions/`）

### 6.1 建立執行（`MissionRunService.start`）

1. 檢查：手臂正在模擬、狀態為 5 秒內的最新資料、非忙碌或載入中、沒有其他執行中的任務。
2. 寫入 `QUEUED` 狀態的執行紀錄，並設定 `active_robot_id`。此欄位具 unique index，
   兩個請求同時建立時由資料庫保證只有一個成功（MariaDB 不支援 partial index，但 unique index 允許多個 NULL）。
3. 交易 commit 後（`@TransactionalEventListener`）才交由執行緒池執行，避免讀取到尚未 commit 的資料。

### 6.2 執行流程（`MissionExecutor`、`programs/ProgramInterpreter`）

```
QUEUED → RUNNING
ProgramInterpreter 依序執行積木：
    move*    → gateway.startMove → 等待該 motion id 結束（finish / failed）
    set_tool → gateway.setIo
    wait / log / 變數 / 迴圈 / 條件 → 於伺服器端計算
SUCCEEDED / FAILED（記錄失敗的積木 id）/ CANCELED → 清除 active_robot_id
```

每個動作具有遞增的 motion id，後端僅以該 id 的結果判斷完成，不會將前一個動作的 `finish:` 狀態誤判為完成。
與模擬器通訊期間不持有資料庫交易；每次狀態更新為獨立的短交易。

### 6.3 失敗與取消

| 情況 | 處理方式 |
|---|---|
| 模擬器拒絕（無法到達、碰撞、軸數不符） | 標記 FAILED，回傳訊息與積木 id；不需送出 cancel |
| 模擬器回報 `failed:*` | 標記 FAILED；不送出 cancel，以保留原始原因 |
| 逾時或連線中斷（結果不確定） | 先送出 cancel，再標記 FAILED |
| 使用者取消 | 於下一個檢查點送出 `cancel`（非鎖定式的 `stop`），標記 CANCELED |
| 後端重啟 | 啟動時將 QUEUED / RUNNING 的執行與比較標記為 FAILED 並釋放手臂 |

## 7. 多手臂比較（`comparisons/ComparisonService.java`）

在同一場景中，依序以多支手臂執行同一任務並彙整結果：

```
對每支手臂：
    SimulationService.start(手臂, 場景)      ← 必要時接手閒置的模擬器
    等待模擬器回報該模型已就緒，且輪詢程序確認手臂待命
    MissionRunService.start(任務, 手臂, comparisonId)
    等待執行結束，記錄結果、訊息、失敗積木、動作數與耗時
```

- 手臂依序執行，因此只需要一個可用的模擬器；多個比較由單一工作執行緒依序處理。
- 工作執行緒沿用發起者的 SecurityContext（`DelegatingSecurityContextRunnable`），稽核日誌與執行紀錄的發起者正確。
- 進度保存於 `comparisons.results`（JSON），前端輪詢取得；各手臂的執行狀態另透過 `/topic/runs` 即時推播。

## 8. 安全性

- **角色權限**：VIEWER < OPERATOR < ADMIN（`SecurityConfig#roleHierarchy`）。查詢為 VIEWER；移動手臂、修改參數、執行任務為 OPERATOR；刪除手臂為 ADMIN。
- **WebSocket 僅允許訂閱**：`WebSocketAuthInterceptor` 拒絕客戶端的 STOMP `SEND`，防止偽造手臂狀態。
- **伺服器端驗證**：積木程式於後端重新解析與驗證（節點數、深度、型別），直譯時限制步數、動作數與等待時間。
- **上傳檔案**：檢查 zip slip、zip bomb、XXE、mesh 路徑跳脫與檔名格式（`ModelPackageReader`、`UrdfParser`、`SceneService`）。
- **模擬器存取**：模擬器不提供身分驗證，正式部署時應僅允許後端存取。docker compose 為方便開發將其對應至主機的 8093、8094 埠，部署於共用網路時應移除。
  模擬器的 DDS 流量限制在容器內（`ROS_LOCALHOST_ONLY=1`），不影響同網段的其他 ROS 2 系統。
- **認證權杖**：目前僅使用 access token，存放於瀏覽器 localStorage。

## 9. 限制與後續規劃

| 限制 | 原因 | 改善方向 |
|---|---|---|
| 後端僅支援單一副本 | 即時狀態存於記憶體、執行緒在單一行程內、STOMP 使用 simple broker | 即時狀態改存 Redis；以資料庫鎖分配執行權；STOMP 改用 RabbitMQ relay |
| 每個模擬器同時模擬一支手臂 | 一個 move_group 對應一個機器人 | 增加模擬器（`SIM_RUNTIMES`），或於 Kubernetes 依需求擴充 |
| 多手臂比較依序執行 | 只需一個可用模擬器 | 依閒置模擬器數量平行執行 |
| 僅有 access token | 尚未實作權杖更新 | 加入 refresh token（HttpOnly cookie）與輪替機制 |
