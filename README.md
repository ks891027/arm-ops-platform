# Arm Ops Platform

**沒有實機，也能模擬任何一家的手臂來做任務。**

- 上傳任何手臂的 URDF，或一鍵匯入開源手臂（UR5e、Panda、Kinova Gen3、FANUC…），平台自動產生 MoveIt 設定並啟動模擬手臂。
- 把工作環境建成**場景**（桌子、料盒、治具、工作站 CAD、手臂安裝位置）。
- 用 **Scratch 式積木**組合任務，在 3D 裡看手臂執行；一次比較多支手臂在同一個場景**做不做得到**。

ROS 2 + MoveIt 都包在 `sim-runtime/` 容器裡，不需要安裝 ROS：clone 下來 `docker compose up` 就能用。
另外也是完整的 Spring Boot 全端作品：登入、RBAC、稽核日誌、檔案上傳（MinIO / S3）、WebSocket、監控、Kubernetes、CI。

```
React（Blockly、three.js）──REST / WebSocket──▶ Spring Boot ──HTTP──▶ sim-runtime × N
                                                  │    │    │            （ROS 2 Humble + MoveIt 2）
                                             MariaDB MinIO Prometheus ──▶ Grafana
```

說明文件：
- [docs/simulation.md](docs/simulation.md)：URDF → 模擬手臂、場景、模擬參數的意思、姿態表、積木、實測結果
- [docs/architecture.md](docs/architecture.md)：後端架構、模擬器池、任務執行、多手臂比較、安全

## 快速開始

需要 Docker（Linux 上的 Docker Engine，或 Windows / macOS 的 Docker Desktop），給 Docker 4 GB 以上記憶體、約 6 GB 磁碟。

```bash
git clone <this repo> && cd arm-ops-platform
cp .env.example .env      # 填密碼；JWT_SECRET 可用 openssl rand -base64 48 產生
docker compose up --build # 第一次要下載 ROS 2 / MoveIt，約 10–20 分鐘
```

打開 <http://localhost:8080>，帳號 `admin@armops.local`，密碼是 `.env` 的 `ADMIN_PASSWORD`。

1. **手臂** → ＋ 新增手臂 → 匯入「Universal Robots UR5e」→ 點進去 → ▶ 啟動模擬，拖滑桿或按 X± / Y± / Z± 移動手臂。
2. **場景** → ＋ 新增場景 → 安裝位置 Z = 750、加一個桌面方塊、一個料盒。
3. 回手臂頁選這個場景，把手臂移到料盒上方，按「儲存目前姿態」。
4. **任務** → ＋ 新增任務 → 積木任務 → 拼好 → 選場景、勾幾支手臂 → 執行並比較。

| 網址 | 內容 |
|---|---|
| <http://localhost:8080> | 前端 |
| <http://localhost:8081/swagger-ui.html> | API 文件 |
| <http://localhost:3000> | Grafana（admin / `GRAFANA_PASSWORD`），資料夾 Arm Ops |
| <http://localhost:9090> | Prometheus |
| <http://localhost:9001> | MinIO console |

## 可以在哪些平台跑

所有映像都在本機用 `docker compose build` 建置，基底映像都是多架構（amd64 + arm64），會自動建出本機架構的版本：

| 平台 | 方式 | 說明 |
|---|---|---|
| Linux（x86_64） | Docker Engine | 開發與測試環境，完整驗證 |
| Windows 10 / 11（x86_64） | Docker Desktop（WSL 2 後端） | 同一套 linux/amd64 映像，跑在 WSL 2 的 Linux VM 裡 |
| macOS Apple Silicon（M1–M4） | Docker Desktop | 原生建出 linux/arm64 映像（ROS 2 Humble 官方有 arm64 套件）；arm64 映像已驗證可以建置，尚未在實體 Mac 上跑過 |
| macOS Intel | Docker Desktop | 同 amd64 |
| Linux arm64（Jetson、Raspberry Pi 5、雲端 Graviton） | Docker Engine | 同 arm64 映像；記憶體至少 4 GB |

注意事項：
- **Windows**：repo 的 `.gitattributes` 強制 LF 換行，避免 `core.autocrlf` 把腳本改成 CRLF 導致容器啟動失敗。建議 clone 在 WSL 檔案系統裡，建置比較快。
- **資源**：實測整套約 1.5 GB 記憶體（backend 約 0.7 GB；每個載入手臂的模擬器約 0.15 GB，規劃時 CPU 會短暫衝高）。Docker Desktop 建議給 4 GB 以上。
- **瀏覽器**：3D 需要 WebGL（Chrome、Edge、Firefox、Safari 都可以）。
- 慢的機器可以在 sim-runtime 設 `ARMOPS_READY_TIMEOUT=300`，給 MoveIt 更多啟動時間。
- 發佈好的多架構 image 在 GHCR（見下方 CI/CD），別人可以直接 `pull`，不用自己 build。

## CI/CD

| 什麼時候 | Workflow | 做什麼 |
|---|---|---|
| 每個 PR、push 到 main | `.github/workflows/ci.yml` | 後端測試（Testcontainers：MariaDB + MinIO）、前端型別檢查與 build、sim-runtime 測試、建所有 image |
| push 版本 tag（`v0.1.0`） | `.github/workflows/release.yml` | 先跑一次 CI → 建 linux/amd64 + linux/arm64 image 推到 GHCR → 建 GitHub Release |
| 每週 | `.github/dependabot.yml` | Maven、npm、Docker 基底映像、Actions 有新版就開 PR |

發版：

```bash
git checkout main && git pull
git tag -a v0.1.0 -m "v0.1.0" && git push origin v0.1.0
```

用發佈好的 image 直接跑（不用自己 build）：

```bash
cp .env.example .env   # 填密碼
ARMOPS_IMAGE_PREFIX=ghcr.io/<github 帳號>/arm-ops ARMOPS_VERSION=0.1.0 \
  docker compose -f docker-compose.yml -f deploy/docker-compose.ghcr.yml up -d --no-build
```

版本號規則：`MAJOR.MINOR.PATCH`；`0.x` 是開發期，API 還可能變。

## 技術對照

| 想練的技術 | 在這個專案的哪裡 |
|---|---|
| Spring Boot / Java 21 | `backend/`：REST、Validation、Scheduling、WebSocket；sealed interface + record + pattern matching（積木直譯器） |
| URDF 上傳與解析 | `models/`：zip 安全檢查（zip slip / zip bomb）、XXE 防護、mesh 路徑解析、參數驗證 |
| 模擬器池 | `models/SimulationService`：有限的模擬器給不限數量的手臂用，自動接手最久沒用的閒置模擬器 |
| 場景 | `scenes/`：物件（方塊、圓柱、球、CAD mesh）、安裝位置，mesh 檔存 MinIO |
| 積木程式 | 前端 Blockly（`blocks.ts`）→ JSON AST → 後端 `programs/` 重新驗證並直譯，執行中的積木即時高亮 |
| 多手臂比較 | `comparisons/`：背景 worker 依序載入手臂、執行、收集結果 |
| 3D 視覺化 | `RobotViewer.tsx`：three.js + urdf-loader，帶 JWT 載入 STL / DAE / OBJ，場景物件與安裝位置 |
| ROS 2 / MoveIt | `sim-runtime/`：從 URDF 自動產生 SRDF、kinematics、ros2_control 設定並啟動 move_group |
| 身分登入 / RBAC | `auth/`：JWT；`SecurityConfig#roleHierarchy`（ADMIN > OPERATOR > VIEWER）＋ `@PreAuthorize` |
| 檔案上傳 | `files/ObjectStore`：MinIO（S3 API），下載經由後端串流 |
| 稽核日誌 | `audit/`：登入、上傳、啟動模擬、執行、比較……都有紀錄；ADMIN 有查詢頁 |
| MariaDB | Flyway migration `db/migration/`；unique index 保證「一台手臂同時只跑一個任務」 |
| 即時推播 | STOMP over WebSocket：`/topic/robots/{id}`、`/topic/runs` |
| Prometheus / Grafana | `/actuator/prometheus`；自訂指標；Grafana dashboard 自動佈建 |
| Docker / Kubernetes | 每個服務一個 Dockerfile；`deploy/k8s/`：Deployment、Service、ConfigMap、Secret、PVC、probe、kustomize |
| CI/CD | GitHub Actions：`ci.yml`（測試 + 建 image）、`release.yml`（多架構 image 推 GHCR + Release）、Dependabot |
| 測試 | JUnit 5、MockRestServiceServer、Testcontainers（MariaDB + MinIO）、Python unittest（URDF 產生器、場景） |

## 本機開發

```bash
docker compose up -d mariadb minio sim-runtime-1 sim-runtime-2
cd backend && ./mvnw spring-boot:run          # :8081，需要 JDK 21+
cd frontend && npm install && npm run dev     # :5173，/api 與 /ws 會 proxy 到 :8081
```

本機跑後端時，模擬器位址是 `http://localhost:8093`、`http://localhost:8094`（`application.yaml` 的預設值）。

## 測試

```bash
cd backend && ./mvnw verify                                   # 需要 Docker（Testcontainers）
cd frontend && npm run build                                  # 含 TypeScript 型別檢查
cd sim-runtime && python3 -m unittest discover -s tests -t .  # URDF、場景、MoveIt 設定產生，不需要 ROS
```

## 專案結構

```
backend/src/main/java/com/yang/armops/
  auth/         JWT、SecurityConfig（角色階層）、登入
  users/        使用者、AdminBootstrap
  audit/        稽核日誌
  models/       手臂（URDF 上傳、解析、參數）、模擬器池、開源手臂匯入
  scenes/       場景（物件、安裝位置、mesh 檔）
  robots/       模擬器實例、即時狀態、手動移動
  gateway/      RobotGateway 介面與模擬器 HTTP 實作
  telemetry/    輪詢模擬器、WebSocket 推播
  poses/        共用姿態表（關節角 + 工具位置）
  programs/     積木程式 AST、parser、直譯器
  missions/     任務、執行狀態機、MissionExecutor
  comparisons/  多手臂比較
  files/        附件上傳（MinIO / S3）
frontend/       React + Vite + TypeScript（Blockly、three.js）
sim-runtime/    ROS 2 Humble + MoveIt 2 模擬器（Python）：URDF + 場景 → MoveIt 設定 → mock 硬體
deploy/         Prometheus、Grafana、Kubernetes
docs/           simulation.md、architecture.md
```

## 設計重點（面試可以講的）

- **任何廠牌的 URDF 都能變成可操作的模擬手臂**：後端只做驗證與保存，MoveIt 設定由 sim-runtime 自動產生；碰撞矩陣刻意保守（只停用相鄰與剛性連接），可疑的接觸列成提醒讓人判斷。
- **場景座標讓任務可以跨手臂比較**：手臂掛在場景的安裝位置下，積木、姿態、TCP 都用場景座標，同一個程式直接拿到不同手臂上跑。
- **有限資源的排程**：模擬器是池，手臂數不限；不打斷執行中的任務，接手最久沒用的閒置模擬器。
- **不信任前端**：積木程式在後端重新驗證，在伺服器端直譯，有步數、動作數、等待時間上限。
- **上傳檔案的安全**：zip slip、zip bomb、XXE、mesh 路徑跳脫、檔名白名單都有檢查與測試。
- **Gateway 隔離外部系統**：和模擬器的通訊都在 `RobotGateway` 後面（和 store 專案的 `PaymentGateway` 同一個模式），測試換成 fake。
- **資料庫保證不變條件**：`mission_runs.active_robot_id` 加 unique index，保證一台手臂同時只有一個執行中的任務。
- **commit 之後才開始執行、長時間工作不佔交易**：`@TransactionalEventListener`；和模擬器溝通時不持有 DB 交易。
- **認得 motion id**：每個動作有遞增 id，不會把上一個動作的 `finish:` 誤判成這一步完成。
- **重啟復原**：後端重啟時把中斷的 run / 比較標成 FAILED；模擬器重啟時自動重新載入手臂。
- **找出並修掉並行問題**：rclpy（Humble）的 ActionClient 不是 thread-safe，偶爾漏掉回應讓動作卡在「執行中」；改成在專屬的單執行緒 executor 送 goal（見 docs/simulation.md）。

## 限制

- backend 目前只能單一 replica（即時狀態、executor、比較 worker 都在同一個行程內）；其他限制見
  [docs/architecture.md](docs/architecture.md#9-限制與下一步) 與 [docs/simulation.md](docs/simulation.md#10-限制)。
- 這是**模擬**平台：沒有物理（重力、接觸力），也不控制真的手臂。
- MinIO 已在 2025 年停止發布社群版 Docker image，這裡用最後一版凍結的 `bitnamilegacy/minio`；
  後端走 S3 API，可以直接換成 RustFS、SeaweedFS 或 AWS S3，只要改 `S3_ENDPOINT`。
