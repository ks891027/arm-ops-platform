# 後端如何串接機器手臂

這份文件說明 arm-ops 後端怎麼讀手臂狀態、怎麼讓手臂動、出錯時怎麼處理。
程式碼位置都以 `backend/src/main/java/com/yang/armops/` 為根目錄。

## 1. 整體架構

```
 瀏覽器 (React)                                   每台手臂上的 ROS 2
 ┌────────────┐  REST /api/**    ┌──────────────────┐  HTTP JSON   ┌──────────────────────────┐
 │ 手臂 / 任務 │ ───────────────▶ │ Spring Boot      │ ───────────▶ │ web_console node  :8591  │
 │ 執行紀錄    │                  │                  │              │   (arm_interface)        │
 │            │ ◀─────────────── │ TelemetryPoller  │ ◀─────────── │   │ /arm_control         │
 └────────────┘  WebSocket/STOMP │ MissionExecutor  │  /api/state  │   ▼ /arm_status          │
                 /topic/**       │ RobotGateway     │              │ mission_node → MoveIt →  │
                                 └──────────────────┘              │ UR / Turin driver        │
                                   │      │      │                 └──────────────────────────┘
                              MariaDB  MinIO  Prometheus
```

瀏覽器**從不直接連手臂**，所有對手臂的讀寫都經過後端。這樣做有三個好處：
- **權限與稽核只做一次**：RBAC 和稽核日誌只要在後端做一次，web_console 本身沒有登入驗證。
- **手臂端負載固定**：不論開了幾個瀏覽器，每台手臂都只被後端一個 poller 讀取。
- **手臂斷線不影響其他功能**：任務紀錄、附件、稽核仍然可以查詢。

## 2. 為什麼接 web_console 的 HTTP API，而不是直接接 ROS 2

| 做法 | 評估 |
|---|---|
| Java 直接當 ROS 2 node（rcljava） | 社群維護不足、要自己編 native library，不實際 |
| rosbridge（WebSocket + JSON） | 可行；但規劃與安全檢查要在 Java 重做一次 |
| **web_console 的 HTTP API（採用）** | 已經包好「先規劃預覽、再執行同一條軌跡」、手臂忙碌時拒絕、預覽過期、起點偏移檢查；後端只要照協定呼叫 |

所有通訊都收在 `RobotGateway` 介面後面（和 store 專案的 `PaymentGateway` 是同一個模式）：

```java
public interface RobotGateway {
    RobotSnapshot fetchState(RobotEndpoint robot);                   // 讀狀態
    MoveHandle startMove(RobotEndpoint robot, MotionCommand command);  // 規劃並開始移動，立即返回
    void cancel(RobotEndpoint robot);                                 // 停止目前動作（不 latch）
    void setIo(RobotEndpoint robot, String pin, int state);           // 數位輸出（模擬夾爪）
    void loadModel(RobotEndpoint robot, byte[] bundleZip);            // 只有模擬手臂：換模型
}
```

之後要改接 rosbridge、gRPC 或 MQTT，只要新寫一個實作，任務與遙測的程式不用動。
模擬手臂（`sim-runtime/`）也實作同一套 HTTP 協定，細節見 [simulation.md](simulation.md)。

## 3. 協定對照（`gateway/WebConsoleRobotGateway.java`）

| 後端呼叫 | HTTP | web_console 在 ROS 那邊做什麼 |
|---|---|---|
| `fetchState` | `GET /api/state` | 回傳 `/joint_states` 與 `/arm_status` 的最新值 |
| `startMove` ① | `POST /api/plan` `{"joints":[6 rad],"speed":"low"}` | 呼叫 MoveIt `/plan_kinematic_path`（Pilz PTP），只規劃不執行，回 `preview_id` |
| `startMove` ② | `POST /api/execute` `{"preview_id":"..."}` | 確認手臂沒離開預覽起點後，發 `/arm_control` `joint_target` |
| `cancel` | `POST /api/arm_control` `{"state":"cancel"}` | mission_node 停止並清掉任務，狀態變成 `failed:cancelled`（不 latch） |

錯誤回應格式是 `{"ok": false, "error": "..."}`，後端依 HTTP 狀態碼分類：

| 狀態碼 | 意義 | 後端轉成 |
|---|---|---|
| 4xx（409 手臂忙碌、422 路徑會撞、預覽失效） | 手臂**有回應但拒絕** | `RobotCommandRejectedException`，訊息原樣保留（例如「手臂正在執行…」） |
| 5xx、連線逾時、連不上 | **不知道手臂做了什麼** | `RobotUnreachableException` |

逾時設定：連線 1 秒、讀取 5 秒（規劃可能要一點時間）。

## 4. 讀狀態：遙測（`telemetry/TelemetryPoller.java`）

每 500 ms（`app.telemetry.poll-interval`）對每台啟用中的手臂呼叫一次 `fetchState`，然後：

1. **狀態有變化才寫一筆 `robot_events`**，例如 `executing:check → failed:ethercat_protection`，或 `OFFLINE`。這就是警報歷史，可以用 `GET /api/robots/{id}/events` 查。
   **先寫資料庫，再更新記憶體**：寫入失敗時，下一次輪詢還會看到同樣的變化並重試，不會漏記警報。
2. **更新記憶體裡的最新狀態**（`RobotStateRegistry`）。這個值每秒變好幾次、只有最新的有意義，所以不寫進資料庫。
3. **推到 WebSocket** 的 `/topic/robots/{id}`，前端即時更新，不用輪詢。

任何讀取失敗（連不上、5xx、4xx、JSON 壞掉）都算 `OFFLINE`，不會繼續顯示上一次的好狀態。
派工時如果最新狀態已經超過 5 秒沒更新，也視為離線。

`/arm_status` 的格式是 `state:detail`（見 arm_control 的 `ARM_STATUS_LIST.md`），由 `gateway/ArmStatus.java` 解析：

| state | 後端判斷 |
|---|---|
| `executing`、`paused` | 忙碌（`isBusy`），不能派新任務 |
| `finish` | 上一個動作完成 |
| `failed` | 失敗，`detail` 是原因（`emergency_stop`、`cancelled`、`ethercat_protection`…） |
| `idle` | 閒置 |

## 5. 讓手臂動：任務執行（`missions/`）

一個 **Mission** 是依序排列的姿態（Pose，6 個關節角）；一個 **MissionRun** 是「某任務在某台手臂上執行一次」。

### 5.1 開始執行（`MissionRunService.start`）

1. **檢查**：手臂已啟用、在線上（看 registry）、`/arm_status` 不是忙碌、沒有其他執行中的 run。
2. **寫入 `QUEUED` 的 run**：`active_robot_id` 欄位設為 robot id。這個欄位有 unique index，兩位操作員同時按下「執行」時，資料庫保證只有一個會成功，另一個得到 409。
3. **寫稽核日誌**，發出 `RunQueued` 事件。
4. **commit 之後**（`@TransactionalEventListener`），`MissionExecutor` 才把工作丟進執行緒池。這樣執行緒不會讀到還沒 commit 的資料。

### 5.2 逐步執行（`MissionExecutor.run`）

```
QUEUED → RUNNING
for 每一步:
    updateProgress(第 i 步)                → 推 /topic/runs
    gateway.startMove(姿態)                → /api/plan + /api/execute
    waitUntilArrived()                     → 每 200 ms 呼叫 /api/state
SUCCEEDED（或 FAILED / CANCELED）           → active_robot_id 清成 NULL，手臂可以接下一個任務
```

資料庫交易都很短（一次狀態更新一個交易）。和手臂溝通的長時間等待不會佔住 DB 連線，這和 store 專案「結帳不把外部呼叫包在交易裡」是同一個原則。

### 5.3 判斷「到位」的細節（`waitUntilArrived`）

剛呼叫 `/api/execute` 時，mission_node 可能還沒收到指令，`/arm_status` 會顯示**上一步留下的舊狀態**（`finish:joint_target` 或 `failed:cancelled`）。如果直接相信它，就會誤判成「已完成」或「已失敗」。所以判斷規則是：

| 看到的狀態 | 判斷 |
|---|---|
| `executing` / `paused` | 記下「看過忙碌」，繼續等 |
| `failed:*` | 只有在看過忙碌之後，或超過 `start-grace`（3 s）之後，才算失敗；原因寫進 run 的 message |
| 關節角距離目標都在 `joint-tolerance`（0.01 rad）以內 | 而且看過忙碌、或狀態是 `finish`、或超過 grace，才算到位 |
| 看過忙碌，之後卻停在別的狀態、也沒到位 | 失敗：「停在目標之前」 |
| 超過 `step-timeout`（120 s） | 送 cancel，標記失敗 |
| 連續 5 次讀不到狀態 | 盡力送 cancel，標記失敗：「與手臂失去連線」 |

失敗時要不要送 cancel，看的是**結果是否確定**：
- **結果不確定，要送 cancel 再釋放手臂**：逾時、失聯、`/api/execute` 回應逾時。這時手臂可能已經接受指令還在動。
- **手臂明確回報 `failed:*`**：**不**送 cancel。否則會把原本的原因（例如會 latch 的 `failed:emergency_stop`）覆蓋成 `failed:cancelled`。
- **手臂拒絕指令（4xx）**：手臂沒有因為我們而動，不需要 cancel。

### 5.4 取消

- **`QUEUED`**：直接標成 `CANCELED`。
- **`RUNNING`**：設定取消旗標。executor 下一次檢查時會送 `{"state":"cancel"}`（**不是** `stop`，因為 `stop` 是會 latch 的急停，要 `clear` 才能恢復），然後把 run 標成 `CANCELED`。
- **最後一步剛好到位時才按取消**：run 會是 `SUCCEEDED`。手臂確實完成了，所以如實回報，API 回 202 只代表「已收到取消請求」。

執行緒池滿了（同時執行的任務超過上限）時，新的 run 會直接標成 `FAILED: Server is busy`，不會卡在 `QUEUED`。
這個寫入發生在 after-commit 的 listener 裡，必須用 `REQUIRES_NEW` 開新交易，
否則會加入已經 commit 的舊交易，結果什麼都沒寫進去（Spring 的常見陷阱）。

### 5.5 後端重啟

執行中的 run 的狀態只存在記憶體裡的執行緒中。後端重啟後（`ApplicationReadyEvent`），
`failInterruptedRuns` 會把所有 `QUEUED` / `RUNNING` 標成 `FAILED: Interrupted`，釋放 `active_robot_id`，
避免手臂永遠被卡住。手臂本身這時可能還在動完最後一步，這一點寫在「限制」裡。

## 6. 安全邊界

- **WebSocket 只能訂閱、不能發送**：`WebSocketAuthInterceptor` 擋掉所有客戶端的 STOMP `SEND`。否則任何已登入的人都能發假的手臂狀態到 `/topic/robots/{id}`，讓其他操作員看到錯的畫面。
- **web_console 沒有登入驗證**：同網段的人都能控制手臂。正式環境應該讓 web_console 只綁 `127.0.0.1` 或機器人內網，只有後端連得到，並設定防火牆。
- **後端負責「誰可以」，手臂負責「能不能」**：
  - 後端：RBAC（VIEWER < OPERATOR < ADMIN，`SecurityConfig#roleHierarchy`）與稽核日誌。
  - 手臂：碰撞檢查、可達性、軟限位都由 MoveIt / mission_node / 控制器判斷，後端只做關節角範圍的表單驗證。
- **急停永遠是硬體與現場的責任**：後端的 cancel 只是軟體層的停止。

## 7. 接上真實手臂

1. 在機器人上啟動 arm_interface，確認 web_console 有開（`launch_web_console:=true`，預設 port 8591）。
2. 在後端主機確認連得到：`curl http://<機器人 IP>:8591/api/state`
3. 用 ADMIN 登入前端，在「手臂」頁新增：名稱隨意，位址填 `http://<機器人 IP>:8591`。
4. 狀態變成綠色後，建立姿態 → 建立任務 → 執行。**第一次請用低速、確認周圍淨空、有人在急停旁邊。**

在 docker compose 裡，後端連的是 mock 手臂（`http://mock-robot-1:8090`）。mock 實作同一套 API，
所以「開發用 mock、現場換真機」只需要改位址。

## 8. 開發時的 mock 手臂（`mock-robot/mock_robot.py`）

這是用 Python 標準函式庫寫的假 web_console，會模擬：
- 關節線性插值運動
- 忙碌時拒絕新指令（409）
- 任一關節超過 ±3.0 rad 視為碰撞（422），方便故意製造失敗
- `cancel` / `stop`（latch，需要 `clear` 才能恢復）
- 用 `MOCK_FAIL_RATE` 讓一定比例的動作中途失敗（`failed:motion_unavailable`）

compose 裡的 `mock-robot-2` 設定成 30% 失敗率，用來展示 `FAILED` 流程。

後端的整合測試不用 Python mock，改用記憶體裡的 `FakeRobotGateway`（測試程式碼）。
這樣測試快又穩定，CI 不需要額外的服務。

## 9. 限制與下一步

| 限制 | 原因 | 怎麼改 |
|---|---|---|
| backend 只能跑一個 replica | live state 存在記憶體、executor 在本機執行緒、WebSocket 用的是 simple broker | registry 改放 Redis；run 的執行權用 DB lock 或 leader election 決定；STOMP 改接 RabbitMQ relay |
| 後端重啟時，正在動的那一步不會被主動停止 | executor 執行緒消失 | 啟動時對 `RUNNING` run 的手臂送 cancel |
| 每台手臂依序輪詢，一台卡住會拖慢其他台 | 迴圈內同步呼叫 | 每台手臂一個排程任務，或改用非同步 client |
| 真機只支援 joint target | web_console 的 `/api/plan` 只收關節角；位姿、相對移動、LIN / FREE 目前只有 sim-runtime 支援 | web_console 加上同樣的 `type` / `motion` 欄位 |
| 只有 access token | 骨架範圍 | 照 store 專案加 refresh token（HttpOnly cookie） |
