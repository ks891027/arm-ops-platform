# Arm Ops Platform

機器手臂維運平台：管理多台手臂、示教姿態、編排任務並派工、即時監看狀態，
附件（照片、rosbag、log）存放在物件儲存，所有操作都留稽核紀錄。

**主打功能：沒有實機也能做任務。** 上傳任何一家手臂的 URDF，平台自動產生 MoveIt 設定並啟動模擬手臂；
再用 Scratch 式的積木組合任務，在網頁上看 3D 手臂執行。詳見 [docs/simulation.md](docs/simulation.md)。

開發與展示時用 **mock 手臂**（模擬 arm_interface web_console 的 HTTP API），不需要 ROS 或實機。
要接真機時，只需要把位址改成機器人上的 web_console。
怎麼串接的請看 [docs/robot-integration.md](docs/robot-integration.md)。

```
React ──REST / WebSocket──▶ Spring Boot ──HTTP──▶ sim-runtime（ROS 2 + MoveIt 模擬）
 (Blockly、three.js)          │    │    │         ├▶ web_console（真機）
                              │    │    │         └▶ mock-robot
                         MariaDB MinIO Prometheus ──▶ Grafana
```

## 技術對照

| 想練的技術 | 在這個專案的哪裡 |
|---|---|
| Spring Boot / Java 21 | `backend/`：REST、Validation、Scheduling、WebSocket；sealed interface + record + pattern matching（積木直譯器） |
| URDF 上傳與解析 | `models/`：zip 安全檢查（zip slip / zip bomb）、XXE 防護、mesh 路徑解析、參數驗證 |
| 積木程式 | 前端 Blockly（`blocks.ts`）→ JSON AST → 後端 `programs/` 重新驗證並直譯執行，執行中的積木即時高亮 |
| 3D 視覺化 | `RobotViewer.tsx`：three.js + urdf-loader，帶 JWT 載入 STL / DAE / OBJ |
| ROS 2 / MoveIt | `sim-runtime/`：從 URDF 自動產生 SRDF、kinematics、ros2_control 設定並啟動 move_group |
| 身分登入 | `auth/`：JWT 登入，`JwtAuthenticationFilter` |
| 權限管理 RBAC | `SecurityConfig#roleHierarchy`（ADMIN > OPERATOR > VIEWER）＋ 各 controller 的 `@PreAuthorize` |
| 表單填寫 | 前端：姿態表單（6 軸）、任務編輯器（動態步驟）、新增手臂；後端 Bean Validation |
| 檔案 / 照片上傳 | `files/`：multipart 上傳到 MinIO（S3 API），下載經由後端串流 |
| 稽核日誌後台 | `audit/`：登入、登入失敗、建立／執行／取消任務、上傳等都會記錄；ADMIN 有查詢頁 |
| MariaDB | Flyway migration `db/migration/V1__initial_schema.sql`；用 unique index 保證「一台手臂同時只跑一個任務」 |
| React | `frontend/`：Vite + TypeScript，STOMP 即時更新 |
| 即時推播 | STOMP over WebSocket：`/topic/robots/{id}`、`/topic/runs` |
| Prometheus / Grafana | `/actuator/prometheus`；自訂指標 `armops_robots_online`、`armops_mission_runs_total`、`armops_mission_step_duration_seconds`；Grafana dashboard 自動佈建 |
| Docker | 每個服務一個 Dockerfile，`docker-compose.yml` 一次起所有服務（含 2 個 sim-runtime） |
| Kubernetes | `deploy/k8s/`：Deployment、Service、ConfigMap、Secret、PVC、probe、kustomize |
| CI/CD | `.github/workflows/ci.yml`：後端測試（Testcontainers）、前端 build、mock 與 sim-runtime 測試、建 image |
| 測試 | JUnit 5、MockRestServiceServer（鎖定 web_console 協定）、Testcontainers MariaDB + MinIO 整合測試、pytest（URDF 產生器） |

MongoDB 沒有放進來：目前資料都是關聯式的。適合用 MongoDB 的場景是大量遙測歷史
（每 500 ms 一筆關節角），可以當作下一步練習。

## 快速開始（全部在 Docker）

需要 Docker。

```bash
cp .env.example .env      # 填密碼；JWT_SECRET 可用 openssl rand -base64 48 產生
docker compose up --build
```

| 網址 | 內容 |
|---|---|
| <http://localhost:8080> | 前端（帳號 `admin@armops.local`，密碼是 `.env` 的 `ADMIN_PASSWORD`） |
| <http://localhost:8081/swagger-ui.html> | API 文件 |
| <http://localhost:3000> | Grafana（admin / `GRAFANA_PASSWORD`），資料夾 Arm Ops |
| <http://localhost:9090> | Prometheus |
| <http://localhost:9001> | MinIO console |

第一次使用（模擬）：
1. 把範例手臂壓成 zip：`cd sim-runtime/samples && zip -r demo-6dof.zip demo-6dof`，在「模型與模擬」頁上傳（或上傳任何廠牌的 URDF zip）。
2. 檢查 3D 預覽與參數 → 建立模擬手臂（約 10–20 秒載入完成）。
3. 「任務」頁 → 新增積木程式 → 儲存並執行。

第一次使用（mock 手臂）：
1. 在「手臂」頁新增兩台：`http://mock-robot-1:8090`、`http://mock-robot-2:8090`（第二台有 30% 失敗率）。
2. 在「姿態」頁輸入或記錄幾個姿態。
3. 在「任務」頁組成任務並執行。
4. 到「執行紀錄」頁看即時進度、取消執行、上傳附件。

## 本機開發

```bash
docker compose up -d mariadb minio mock-robot-1 mock-robot-2 sim-runtime-1 sim-runtime-2
cd backend && ./mvnw spring-boot:run          # :8081，需要 JDK 21+
cd frontend && npm install && npm run dev     # :5173，/api 與 /ws 會 proxy 到 :8081
```

本機跑後端時，手臂位址填 `http://localhost:8091` / `http://localhost:8092`。

## 測試

```bash
cd backend && ./mvnw verify                        # 需要 Docker（Testcontainers）
cd frontend && npm run build                       # 含 TypeScript 型別檢查
cd mock-robot && python3 -m unittest -v
cd sim-runtime && python3 -m unittest discover -s tests -t .   # URDF 解析與 MoveIt 設定產生，不需要 ROS
```

## 專案結構

```
backend/src/main/java/com/yang/armops/
  auth/       JWT、SecurityConfig（角色階層）、登入
  users/      使用者、AdminBootstrap
  audit/      稽核日誌
  robots/     手臂、即時狀態 registry、狀態事件
  gateway/    RobotGateway 介面與 web_console HTTP 實作  ← 串接機器人
  telemetry/  輪詢手臂、WebSocket 推播
  poses/      姿態（手動輸入 / 從手臂記錄）
  models/     URDF 上傳、解析、模擬參數、模擬槽位      ← 任何手臂都能模擬
  programs/   積木程式 AST、parser、直譯器              ← Scratch 式任務
  missions/   任務、執行狀態機、MissionExecutor          ← 派工與執行
  files/      附件上傳（MinIO / S3）
frontend/     React + Vite + TypeScript（Blockly、three.js）
sim-runtime/  ROS 2 Humble + MoveIt 模擬手臂（Python）：URDF → MoveIt 設定 → mock 硬體
mock-robot/   假 web_console（Python 標準函式庫）
deploy/       Prometheus、Grafana、Kubernetes
docs/         robot-integration.md、simulation.md
```

## 設計重點（面試可以講的）

- **任何廠牌的 URDF 都能變成可操作的模擬手臂**：後端只做驗證與保存，MoveIt 設定由 sim-runtime 產生；模擬手臂講的是和真機相同的 HTTP 協定，所以任務執行器不用分兩套。
- **不信任前端**：積木程式在前端編譯成 AST，後端再驗證一次並在伺服器端直譯，有步數、動作數、等待時間上限。
- **上傳檔案的安全**：zip slip、zip bomb、XXE、mesh 路徑跳脫都有檢查與測試。

- **Gateway 隔離外部系統**：手臂通訊都在 `RobotGateway` 後面，和 store 專案的 `PaymentGateway` 是同一個模式。測試換成 fake，未來可以換 rosbridge。
- **資料庫保證不變條件**：`mission_runs.active_robot_id` 加 unique index。MariaDB 沒有 partial index，但 unique index 允許多個 NULL，所以「執行中才填值、結束清成 NULL」就能保證一台手臂只有一個執行中的任務。
- **commit 之後才開始執行**：`@TransactionalEventListener`，避免背景執行緒讀到還沒 commit 的資料。
- **長時間工作不佔交易**：和手臂溝通時不持有 DB 交易，每次狀態更新是一個短交易。
- **狀態機**：`MissionStatus` 集中定義合法轉換，加上 `@Version` 樂觀鎖。
- **處理真實世界的雜訊**：`/arm_status` 會殘留上一步的狀態，所以要用「看過忙碌、grace 時間、關節角到位」三個條件一起判斷（見 docs）。
- **重啟復原**：後端啟動時，把中斷的 run 標成 FAILED，釋放手臂。
- **即時資料 vs 歷史資料**：最新狀態放記憶體並用 WebSocket 推播；只有狀態「轉換」才寫進資料庫。

## 限制

backend 目前只能單一 replica（即時狀態和 executor 都在同一個行程內），其他限制見
[docs/robot-integration.md](docs/robot-integration.md#9-限制與下一步)。

**注意**：
- MinIO 已在 2025 年停止發布社群版 Docker image，這裡用的是最後一版凍結的 `bitnamilegacy/minio`。
- 後端走的是 S3 API，所以可以直接換成 RustFS、SeaweedFS 或 AWS S3，只要改 `S3_ENDPOINT`。
