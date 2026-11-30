# 後端架構

這份文件說明後端怎麼管理模擬器、讀手臂狀態、執行任務、處理錯誤。
程式碼位置以 `backend/src/main/java/com/yang/armops/` 為根目錄。模擬器本身見 [simulation.md](simulation.md)。

## 1. 整體架構

```
 瀏覽器 (React)                                          sim-runtime 容器（模擬器池）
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

瀏覽器**從不直接連模擬器**，所有讀寫都經過後端：
- **權限與稽核只做一次**：RBAC 和稽核日誌在後端，模擬器本身沒有登入驗證（只在內部網路）。
- **模擬器負載固定**：不論開了幾個瀏覽器，每個模擬器只被後端一個 poller 讀取。
- **模擬器重啟不影響資料**：手臂、場景、任務、紀錄都在 MariaDB / MinIO。

## 2. 資料模型

| 資料 | 表 | 說明 |
|---|---|---|
| 手臂（機型） | `robot_models` | 上傳的 URDF（mesh 在 MinIO）、模擬參數 |
| 模擬器實例 | `robots` | 每個機型一列；`base_url` 只有在模擬中才有值（佔用哪個模擬器）、`scene_id` 是載入的場景 |
| 場景 | `scenes` | 安裝位置、地板、物件（JSON），mesh 檔在 MinIO |
| 姿態 | `poses` | 所有手臂共用：關節角（任意軸數）＋工具位置（世界座標）＋來源手臂 |
| 任務 | `missions` / `mission_steps` | 積木程式（AST + Blockly workspace）或簡易任務（姿態清單） |
| 執行 | `mission_runs` / `run_logs` | 一次執行；記錄場景、所屬比較 |
| 多手臂比較 | `comparisons` | 一個任務、一個場景、多支手臂的結果（JSON） |

## 3. RobotGateway：和模擬器溝通的唯一出口

```java
public interface RobotGateway {
    RobotSnapshot fetchState(RobotEndpoint robot);                    // 讀狀態
    MoveHandle startMove(RobotEndpoint robot, MotionCommand command);  // 規劃並開始移動，立即返回
    void cancel(RobotEndpoint robot);                                  // 停止目前動作（不 latch）
    void setIo(RobotEndpoint robot, String pin, int state);            // 數位輸出（模擬夾爪）
    void loadModel(RobotEndpoint robot, byte[] bundleZip);             // 換手臂 / 場景
    JsonNode samples(RobotEndpoint runtime);                           // 開源手臂清單
}
```

實作是 `gateway/SimRuntimeGateway.java`（HTTP JSON），測試用記憶體裡的 `FakeRobotGateway`。
和 store 專案的 `PaymentGateway` 同一個模式：之後要接別的模擬器或真的控制器，只要再寫一個實作。

錯誤分類：

| 狀況 | 後端轉成 | 意義 |
|---|---|---|
| 4xx（409 忙碌、422 搆不到 / 會撞） | `RobotCommandRejectedException` | 模擬器**有回應但拒絕**，訊息原樣給使用者 |
| 5xx、逾時、連不上 | `RobotUnreachableException` | 不知道發生什麼事 |

讀狀態、規劃、IO、取消這類可以重做的請求，連線失敗會重試一次（keep-alive 連線可能已被對方關閉）；
**`/api/execute` 永遠不重試**，否則同一個動作可能被執行兩次。

## 4. 模擬器池（`models/SimulationService.java`）

模擬器（sim-runtime 容器）數量有限（compose 預設 2 個），手臂數量不限：

1. 打開手臂頁按「啟動模擬」，或任務要在某支手臂上跑時，呼叫 `start(modelId, sceneId)`。
2. 已經在跑、場景一樣 → 什麼都不做；場景不同 → 重新推送。
3. 沒在跑 → 找**空的模擬器**；沒有空的，就把**最久沒用、而且沒有在執行任務**的手臂停掉，接手它的模擬器。
4. 把「URDF + mesh + 參數 + 場景物件 + 場景 mesh」打包成 zip，`POST /api/model` 給模擬器。

`start` 是 `synchronized`（後端只有一個 replica），避免兩個請求同時搶到同一個模擬器。
模擬器重啟後會回報 `unloaded:`，poller 偵測到就自動重新推送（每支手臂 30 秒最多一次）。

## 5. 讀狀態：遙測（`telemetry/TelemetryPoller.java`）

每 500 ms 對每個模擬中的手臂呼叫 `fetchState`，然後：

1. **狀態有變化才寫一筆 `robot_events`**（例如 `executing:lin → failed:cancelled`）。先寫資料庫，再更新記憶體。
2. **更新記憶體裡的最新狀態**（`RobotStateRegistry`）：每秒變好幾次、只有最新的有意義，不寫資料庫。
3. **推到 WebSocket** `/topic/robots/{id}`，前端的 3D 手臂即時跟著動。

`arm_status` 的格式是 `state:detail`，由 `gateway/ArmStatus.java` 解析：`executing` / `loading` 算忙碌，
`unloaded` 或 `failed:model_error` 代表沒有可用的模型。

## 6. 執行任務（`missions/`）

### 6.1 開始（`MissionRunService.start`）

1. 檢查：手臂在模擬中、狀態新鮮（5 秒內）、不是忙碌或載入中、沒有其他執行中的 run。
2. 寫入 `QUEUED` 的 run，`active_robot_id` = robot id。這欄有 unique index：
   兩個人同時按執行，資料庫保證只有一個成功（MariaDB 沒有 partial index，但 unique index 允許多個 NULL）。
3. **commit 之後**（`@TransactionalEventListener`）才把工作丟進執行緒池，避免讀到還沒 commit 的資料。

### 6.2 執行（`MissionExecutor` + `programs/ProgramInterpreter`）

```
QUEUED → RUNNING
ProgramInterpreter 逐塊執行積木：
    move*   → gateway.startMove → 等「這個 motion id」結束（finish / failed）
    set_tool→ gateway.setIo
    wait / log / 變數 / 迴圈 / 條件 → 在伺服器端計算
SUCCEEDED / FAILED（記下失敗的積木 id）/ CANCELED → active_robot_id 清成 NULL
```

每個動作都有遞增的 motion id，後端等的是**這個** id 的結果，不會把上一個動作留下的 `finish:` 誤判成完成。
和模擬器溝通時不持有 DB 交易；每次狀態更新是一個短交易。

### 6.3 失敗與取消

| 狀況 | 處理 |
|---|---|
| 模擬器拒絕（搆不到、會撞、軸數不符） | 直接 FAILED，訊息與積木 id 給前端標在積木上，不用送 cancel |
| 模擬器回報 `failed:*` | FAILED，**不**送 cancel（避免蓋掉原本的原因） |
| 逾時、失聯（結果不確定） | 先送 cancel 再 FAILED |
| 使用者取消 | 下一個檢查點送 `cancel`（不是會 latch 的 `stop`），標成 CANCELED |
| 後端重啟 | 啟動時把 QUEUED / RUNNING 的 run 和比較標成 FAILED，釋放手臂 |

## 7. 多手臂比較（`comparisons/ComparisonService.java`）

「這個任務、這個場景，哪些手臂做得到？」

```
for 每支手臂:
    SimulationService.start(手臂, 場景)      ← 可能接手別的閒置模擬器
    等模擬器回報「這個模型 ready」，而且 poller 也看到它待命
    MissionRunService.start(任務, 手臂, comparisonId)
    等 run 結束，記下：結果、訊息、失敗的積木、動作數、秒數
```

- 手臂**依序**執行，所以只需要一個空的模擬器；多個比較在單一 worker 執行緒排隊。
- worker 執行緒帶著發起者的 SecurityContext（`DelegatingSecurityContextRunnable`），稽核日誌和 run 的「誰發起」都正確。
- 進度存在 `comparisons.results`（JSON），前端每 0.8 秒輪詢；每支手臂的 run 本身仍透過 `/topic/runs` 即時推送。

## 8. 安全邊界

- **RBAC**：VIEWER < OPERATOR < ADMIN（`SecurityConfig#roleHierarchy`）。看資料 VIEWER；移動手臂、改參數、執行任務 OPERATOR；刪除手臂 ADMIN。
- **WebSocket 只能訂閱、不能發送**：`WebSocketAuthInterceptor` 擋掉客戶端的 STOMP `SEND`，避免有人推假的手臂狀態。
- **不信任前端**：積木程式在後端重新解析與驗證（節點數、深度、型別），直譯時有步數、動作數、等待時間上限。
- **上傳檔案**：zip slip、zip bomb、XXE、mesh 路徑跳脫、檔名白名單都有檢查（`ModelPackageReader`、`UrdfParser`、`SceneService`）。
- **模擬器在內部網路**：沒有登入驗證，compose / k8s 只讓後端連得到；模擬器的 DDS 流量限制在容器內（`ROS_LOCALHOST_ONLY=1`）。

## 9. 限制與下一步

| 限制 | 原因 | 怎麼改 |
|---|---|---|
| backend 只能一個 replica | 即時狀態在記憶體、executor 與比較 worker 在本機執行緒、STOMP 用 simple broker | registry 改放 Redis；run 執行權用 DB lock；STOMP 接 RabbitMQ relay |
| 每個模擬器同時一支手臂 | 一個 move_group 一個機器人 | 多開幾個 sim-runtime（`SIM_RUNTIMES`），或 k8s 依需求擴充 |
| 比較是依序執行 | 簡單、只需要一個空模擬器 | 依空閒模擬器數平行執行 |
| 只有 access token | 骨架範圍 | 照 store 專案加 refresh token（HttpOnly cookie） |
