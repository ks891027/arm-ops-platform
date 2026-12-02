# Arm Ops Platform

以網頁模擬機器手臂執行任務的平台。上傳任一廠牌手臂的 URDF，系統自動產生 MoveIt 2 設定並啟動模擬；
使用者在場景中以積木組合任務，並可比較多支手臂完成同一任務的能力。不需要實體手臂，也不需要在本機安裝 ROS。

## 功能

- **手臂匯入**：上傳 URDF 套件（zip，含 mesh），或從內建清單匯入開源手臂（UR5e、UR10e、Kinova Gen3、Franka Panda、FANUC M-10iA、Pilz PRBT）。
- **自動產生模擬設定**：由 URDF 產生 SRDF、運動學、關節限制與 ros2_control 設定，於 MoveIt 2 + mock 硬體上執行。
- **3D 模擬與手動操作**：即時顯示手臂狀態與 TCP，支援關節滑桿、直角座標微動、夾爪 IO。
- **場景**：設定手臂安裝位置、地板與物件（方塊、圓柱、球、STL / OBJ / DAE 模型），規劃時自動避障與碰撞檢查。
- **共用姿態表**：記錄關節角與工具位置（場景座標），可跨手臂使用並檢查軸數。
- **任務**：簡易任務（姿態序列）或積木任務（移動、直線、夾爪、等待、迴圈、條件、變數），執行中即時標示積木。
- **多手臂比較**：同一任務、同一場景依序在多支手臂上執行，彙整成功與否、失敗原因、動作數與耗時。
- **平台功能**：JWT 登入、角色權限（VIEWER / OPERATOR / ADMIN）、稽核日誌、附件儲存（S3 相容）、WebSocket 即時推播、Prometheus / Grafana 監控。

## 架構

```
React（Blockly、three.js）──REST / WebSocket──▶ Spring Boot ──HTTP──▶ sim-runtime × N
                                                  │    │    │            （ROS 2 Humble + MoveIt 2）
                                             MariaDB MinIO Prometheus ──▶ Grafana
```

| 元件 | 技術 | 說明 |
|---|---|---|
| `frontend/` | React、TypeScript、Vite、Blockly、three.js | 操作介面、積木編輯器、3D 檢視 |
| `backend/` | Java 21、Spring Boot 3.5、Spring Security、JPA、Flyway | API、權限、模擬器排程、任務執行、多手臂比較 |
| `sim-runtime/` | ROS 2 Humble、MoveIt 2、ros2_control、Python | 每個容器模擬一支手臂：產生設定、規劃、執行 |
| MariaDB | 11.4 | 手臂、場景、姿態、任務與執行紀錄 |
| MinIO | S3 API | URDF 套件、場景模型、附件 |
| Prometheus / Grafana | | 指標收集與儀表板 |

詳細說明：
- [docs/simulation.md](docs/simulation.md)：URDF 轉換流程、模擬參數、場景、姿態、積木、驗證結果
- [docs/architecture.md](docs/architecture.md)：後端架構、模擬器排程、任務執行、多手臂比較、安全性
- [docs/pitfalls.md](docs/pitfalls.md)：已修正缺陷的原因與修正方式、已知的設計取捨
- [deploy/k8s/README.md](deploy/k8s/README.md)：Kubernetes 部署

## 快速開始

需求：Docker（Linux 的 Docker Engine，或 Windows / macOS 的 Docker Desktop），可用記憶體 4 GB 以上、磁碟約 6 GB。

```bash
git clone https://github.com/ks891027/arm-ops-platform.git
cd arm-ops-platform
cp .env.example .env
sed -i.bak "s|^JWT_SECRET=.*|JWT_SECRET=$(openssl rand -base64 48)|" .env && rm .env.bak   # 產生 JWT 金鑰；其他密碼請於 .env 中修改
```

接著擇一啟動：

```bash
# 方式一：使用已發佈的映像（不需建置，下載約 3 GB）
ARMOPS_IMAGE_PREFIX=ghcr.io/ks891027/arm-ops ARMOPS_VERSION=0.1.0 \
  docker compose -f docker-compose.yml -f deploy/docker-compose.ghcr.yml up -d --no-build

# 方式二：從原始碼建置（首次需下載 ROS 2 / MoveIt，約 10–20 分鐘）
docker compose up --build -d
```

以 `docker compose ps` 確認服務皆已啟動後，開啟 <http://localhost:8080>，以 `admin@armops.local` 與 `.env` 中的 `ADMIN_PASSWORD` 登入。

| 位址 | 服務 |
|---|---|
| <http://localhost:8080> | 網頁介面 |
| <http://localhost:8081/swagger-ui.html> | API 文件（OpenAPI） |
| <http://localhost:3000> | Grafana（帳號 admin，密碼 `GRAFANA_PASSWORD`） |
| <http://localhost:9090> | Prometheus |
| <http://localhost:9001> | MinIO 管理介面 |

### 停止與移除

```bash
docker compose stop        # 停止服務，保留容器與資料；以 docker compose start 恢復
docker compose down        # 移除容器，保留資料（資料庫、上傳的手臂、場景）
docker compose down -v     # 移除容器並刪除所有資料
```

使用已發佈映像（方式一）時，指令需加上相同的 `-f docker-compose.yml -f deploy/docker-compose.ghcr.yml`。
`.env` 中的密碼於首次啟動時寫入資料庫；之後若要變更，需先以 `docker compose down -v` 清除資料。

## 使用流程

1. **手臂** → 新增手臂：上傳 URDF 套件或匯入開源手臂，進入手臂頁後按「啟動模擬」。
2. **場景** → 新增場景：設定安裝位置、地板與物件，必要時上傳工作站模型。
3. 在手臂頁選擇場景，移動手臂並「儲存目前姿態」。
4. **任務** → 新增任務：選擇簡易任務或積木任務並編輯。
5. 執行：選擇場景與一支或多支手臂，檢視執行過程與比較結果。

## 設定

`.env`（由 `.env.example` 複製）：

| 變數 | 說明 |
|---|---|
| `DB_PASSWORD`、`DB_ROOT_PASSWORD` | MariaDB 密碼 |
| `JWT_SECRET` | JWT 簽章金鑰，至少 32 字元 |
| `ADMIN_EMAIL`、`ADMIN_PASSWORD` | 首次啟動時建立的管理員帳號 |
| `S3_ACCESS_KEY`、`S3_SECRET_KEY` | 物件儲存帳號 |
| `GRAFANA_PASSWORD` | Grafana 管理員密碼 |

其他：

| 變數 | 位置 | 說明 |
|---|---|---|
| `SIM_RUNTIMES` | backend | 模擬器位址清單（逗號分隔）；增加模擬器即可同時模擬更多手臂 |
| `S3_ENDPOINT` | backend | S3 相容儲存位址，可改用 AWS S3、RustFS、SeaweedFS 等 |
| `ARMOPS_READY_TIMEOUT` | sim-runtime | 等待 MoveIt 啟動的秒數（預設 90），效能較低的機器可調高 |

## 支援平台

所有服務映像均以多架構基底建置（linux/amd64、linux/arm64），於建置時自動對應主機架構。

| 平台 | 執行方式 | 驗證狀態 |
|---|---|---|
| Linux x86_64 | Docker Engine | 已完整驗證 |
| Windows 10 / 11 | Docker Desktop（WSL 2） | 使用 linux/amd64 映像 |
| macOS（Intel） | Docker Desktop | 使用 linux/amd64 映像 |
| macOS（Apple Silicon） | Docker Desktop | 使用 linux/arm64 映像；已驗證可建置，尚未於實機執行驗證 |
| Linux arm64 | Docker Engine | 使用 linux/arm64 映像 |

- 資源用量（實測）：整體約 1.5 GB 記憶體；後端約 0.7 GB，每個已載入手臂的模擬器約 0.15 GB。
- Windows：`.gitattributes` 固定使用 LF 換行，避免 `core.autocrlf` 造成容器腳本無法執行；建議將專案放在 WSL 檔案系統中。
- 瀏覽器需支援 WebGL。

## 開發

```bash
docker compose up -d mariadb minio sim-runtime-1 sim-runtime-2
cd backend && ./mvnw spring-boot:run          # :8081，需要 JDK 21
cd frontend && npm install && npm run dev     # :5173，/api 與 /ws 轉送至 :8081
```

本機執行後端時，預設模擬器位址為 `http://localhost:8093`、`http://localhost:8094`。

測試：

```bash
cd backend && ./mvnw verify                                   # 單元與整合測試（Testcontainers，需要 Docker）
cd frontend && npm run build                                  # TypeScript 型別檢查與建置
cd sim-runtime && python3 -m unittest discover -s tests -t .  # URDF、場景與 MoveIt 設定產生（不需 ROS）
```

## CI/CD

| 觸發條件 | Workflow | 內容 |
|---|---|---|
| Pull request、推送至 main | `.github/workflows/ci.yml` | 後端測試、前端建置、sim-runtime 測試、建置所有映像 |
| 推送版本標籤（`v*.*.*`） | `.github/workflows/release.yml` | 執行 CI → 建置 linux/amd64 + linux/arm64 映像並推送至 GHCR → 建立 GitHub Release |

## 專案結構

```
backend/src/main/java/com/yang/armops/
  auth/         JWT、安全性設定、登入
  users/        使用者管理
  audit/        稽核日誌
  models/       手臂（URDF 上傳、解析、參數）、模擬器排程、開源手臂匯入
  scenes/       場景（物件、安裝位置、模型檔）
  robots/       模擬器實例、即時狀態、手動操作
  gateway/      模擬器通訊介面與 HTTP 實作
  telemetry/    狀態輪詢、WebSocket 推播
  poses/        共用姿態表
  programs/     積木程式解析與直譯
  missions/     任務與執行
  comparisons/  多手臂比較
  files/        物件儲存與附件
frontend/       網頁介面
sim-runtime/    模擬器（ROS 2 Humble + MoveIt 2）
deploy/         Prometheus、Grafana、Kubernetes、GHCR compose 設定
docs/           技術文件
```

## 已知限制

- 僅做幾何層級的模擬（可達性、碰撞），不包含重力、接觸力等物理效果，也不控制實體手臂。
- 僅接受 URDF；xacro 需先展開（`ros2 run xacro xacro robot.urdf.xacro > robot.urdf`）。
- 每個模擬器同時模擬一支手臂；多手臂比較依序執行。
- 後端目前僅支援單一副本（即時狀態與執行緒在同一行程內）。

其他細節見 [docs/architecture.md](docs/architecture.md#9-限制與後續規劃) 與 [docs/simulation.md](docs/simulation.md#10-限制)。

## 第三方元件

- 開源手臂描述來自 ROS 套件（BSD / Apache 2.0 授權），於建置模擬器映像時由 apt 安裝，不包含在本 repository 中；各手臂授權見 [docs/simulation.md](docs/simulation.md)。
- 物件儲存使用 `bitnamilegacy/minio`（MinIO 已停止發布社群版映像）；後端使用標準 S3 API，可替換為其他 S3 相容服務。
