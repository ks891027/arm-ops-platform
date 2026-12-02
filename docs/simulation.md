# 手臂模擬

本文件說明 URDF 如何轉換為可操作的模擬手臂，以及場景、模擬參數、姿態與積木任務的運作方式。
ROS 2 與 MoveIt 2 均封裝於 `sim-runtime/` 容器中，使用時不需另外安裝 ROS。

```
瀏覽器 ──上傳 zip / 匯入開源手臂──▶ Spring Boot ──解析、驗證 URDF──▶ MinIO（原始檔）
                                     │
                                     │ POST /api/model（URDF、mesh、參數、場景、場景模型）
                                     ▼
                 sim-runtime 容器 × N（ROS 2 Humble，linux/amd64、linux/arm64）
                   generator.py → SRDF、kinematics、joint_limits、ros2_controllers
                   ros2 launch  → robot_state_publisher + ros2_control（mock 硬體）+ move_group
                   bridge.py    → HTTP :8090（規劃、執行、狀態、IO）
```

## 1. 操作流程

1. **手臂** → 新增手臂：上傳 `.zip`（URDF 與 mesh，可附 `robot.yaml`），或自清單匯入開源手臂。
2. 進入手臂頁：確認 3D 外觀與關節方向，調整模擬參數（第 4 節），按「啟動模擬」（約 5–20 秒）。
3. **場景** → 新增場景：設定手臂安裝位置、地板與物件，或上傳工作站模型（STL / OBJ / DAE）。
4. 於手臂頁選擇場景，以關節滑桿或直角座標微動移動手臂，並「儲存目前姿態」。
5. **任務** → 新增任務：選擇「簡易任務」或「積木任務」。
6. 執行：選擇場景與一支或多支手臂。系統依序載入並執行，產生比較表（結果、失敗原因、動作數、耗時），
   並於失敗的積木上標示各手臂的錯誤訊息。

### 開源手臂

開源手臂取自模擬器映像中安裝的 ROS 套件（`sim-runtime/sim_runtime/samples.py`），本 repository 不包含任何廠商檔案。

| 手臂 | 軸數 | ROS 套件 | 授權 |
|---|---|---|---|
| Universal Robots UR5e / UR10e | 6 | `ur_description` | BSD-3-Clause |
| Kinova Gen3 | 7 | `kortex_description` | BSD |
| Franka Emika Panda | 7 | `moveit_resources_panda_description` | BSD |
| FANUC M-10iA | 6 | `moveit_resources_fanuc_description` | BSD |
| Pilz PRBT | 6 | `moveit_resources_prbt_support` | Apache 2.0 |
| Demo 6-DOF | 6 | 本專案（`sim-runtime/samples/demo-6dof`） | — |

匯入時已展開 xacro、整理 mesh 路徑，並預先設定 Home 與 TCP 等參數。

### robot.yaml（選用）

置於上傳的 zip 中，作為模擬參數的初始值：

```yaml
urdf: urdf/my_arm.urdf                 # zip 中有多個 .urdf 時指定
base_link: base_link
tip_link: tool0
tcp_offset: [0, 0, 0.10, 0, 0, 0]      # 相對 tip_link，單位公尺與弧度
home_pose: [0, -0.5, 1.2, 0, 1.0, 0]   # 每個手臂關節一個值（弧度）
max_acceleration: 2.0                  # rad/s²
allowed_collisions:
  - [left_finger, right_finger]
```

## 2. 上傳處理（`backend/.../models/`）

| 步驟 | 類別 | 說明 |
|---|---|---|
| 讀取 zip | `ModelPackageReader` | 上限 3000 個檔案、總計 500 MB、單檔 200 MB（防範 zip bomb）；拒絕 `..` 與絕對路徑（防範 zip slip） |
| 解析 URDF | `UrdfParser` | 停用 DOCTYPE（防範 XXE）；取得根 link、關節鏈與手臂關節 |
| 解析 mesh 路徑 | `ModelPackageReader#resolveMesh` | 支援 `package://pkg/...`、相對路徑、`file://`；找不到的 mesh 自 URDF 移除並列入提醒 |
| 推定末端 | `UrdfStructure#guessTip` | 沿關節鏈向下，在分岔（例如夾爪兩指）前停止 |
| 檢查 | `RobotModelService` | 有外觀但無碰撞幾何、缺少速度限制、mimic 關節等列為提醒，不阻擋上傳 |
| 儲存 | `ObjectStore`（MinIO） | 原始檔存 MinIO，結構與參數存 MariaDB；資料庫寫入失敗時刪除已上傳的物件 |

## 3. MoveIt 設定產生（`sim-runtime/sim_runtime/generator.py`）

| 產生的檔案 | 內容 |
|---|---|
| `sim.urdf` | 以 `armops_world` 為新的根：手臂依場景安裝位置掛於其下，場景物件亦固定於其下；mesh 改為 `file://`；移除廠商的 `<ros2_control>`、gazebo、transmission，改用 `mock_components/GenericSystem`；加入 `armops_tcp` |
| `sim.srdf` | 規劃群組 `arm`（base → tcp）；僅停用「相鄰」與「剛性連接」的 link 組合 |
| `kinematics.yaml` | KDL，timeout 0.1 s |
| `joint_limits.yaml` | URDF 速度限制與設定的加速度；Pilz 所需的直角座標限制 |
| `ros2_controllers.yaml` | `joint_state_broadcaster` 與 `arm_controller`（JointTrajectoryController） |
| `meta.json` | 群組、控制器、關節、Home、場景物件名稱、提醒 |

**碰撞矩陣採保守策略。** MoveIt Setup Assistant 以隨機取樣停用「未曾碰撞」的 link 組合，取樣不足時可能停用實際會碰撞的組合，
導致規劃出的路徑發生自我碰撞。本系統僅停用必然安全的組合；在 Home 姿態即互相接觸的 link 會列為提醒，
由使用者確認後加入「允許碰撞」。

## 4. 模擬參數

| 參數 | 說明 | 調整時機 |
|---|---|---|
| **Base link** | 規劃群組的起點，通常為手臂底座（URDF 根） | 一般不需調整 |
| **Tip link** | 規劃群組的終點，即最後一軸的法蘭（tool0 / flange） | 自動推定有誤時 |
| **TCP 偏移** | 工具中心點相對 tip link 的位置與角度（mm、度） | 安裝夾爪或其他工具時，設定工具尖端相對法蘭的位置。積木中的座標、直線移動與姿態的工具位置皆以此點為準 |
| **Home** | 模擬開始時的關節角，亦為「回 Home」的目標 | 全部 0° 常為奇異姿態（手臂伸直），會導致規劃失敗，應設定一般工作姿態 |
| **最大角加速度** | 各關節的加速度上限（rad/s²）；URDF 不含此值，PTP / LIN 規劃器需要 | 動作過快或過慢時 |
| **允許碰撞的 link 組合** | 碰撞檢查忽略的 link 組合 | 兩個 link 結構上恆接觸（例如夾爪兩指）時；僅在確認無害時加入 |

地板、物件與安裝位置屬於場景（第 5 節），由所有手臂共用。

## 5. 場景與座標系

- **場景座標**：Z 軸朝上，原點位於地板。手臂依「安裝位置」（x、y、z、roll、pitch、yaw）放置，
  例如安裝於 75 cm 高的桌面時 Z = 750 mm；倒吊安裝時 R = 180°。
- **物件**：方塊（長、寬、高）、圓柱（半徑、長度）、球（半徑）、模型檔（STL / OBJ / DAE，單位可選 mm、cm、m）。
  物件以固定 link 加入 URDF，MoveIt 規劃時納入避障與碰撞檢查。
- **一致的座標**：積木中的位置、姿態表的工具位置與畫面上的 TCP 均為場景座標，
  因此同一任務可直接於不同手臂上執行與比較，無需換算各手臂的基座座標。
- 變更場景時，模擬器重新載入（約 5–20 秒）。

## 6. 模擬器 API（`sim-runtime/sim_runtime/bridge.py`）

| API | 說明 |
|---|---|
| `GET /api/state` | 關節角、`arm_status`、TCP（場景座標）、IO、目前動作的 id 與狀態 |
| `POST /api/plan` | `type`：`joint` / `pose` / `relative`；`motion`：`PTP` / `LIN` / `FREE`；`velocity`：0–1 |
| `POST /api/execute` | 執行已規劃的軌跡，回傳 `motion_id` |
| `POST /api/arm_control` | `cancel` / `stop`（鎖定）/ `clear` |
| `POST /api/io` | 數位輸出（夾爪） |
| `GET` / `POST /api/model` | 查詢載入狀態與提醒 / 載入手臂與場景 |
| `GET /api/samples`、`/api/samples/{id}.zip` | 開源手臂清單與套件 |

- **PTP / LIN**：使用 Pilz industrial motion planner。位姿目標先以 `/compute_ik`（考慮碰撞、以目前姿態為初始值）求得關節角，再交由 Pilz 規劃。
- **FREE**：使用 OMPL RRTConnect，可繞過障礙物。
- **錯誤訊息**：說明失敗原因，例如目標無法到達或發生碰撞、直線路徑受阻（建議改用 FREE）、手臂目前已與物件接觸。
- **Action client**：rclpy（Humble）的 ActionClient 非 thread-safe，自其他執行緒送出 goal 時可能遺失回應，
  使動作狀態停留在「執行中」。因此 action client 使用獨立的單執行緒 executor，goal 與取消請求均由該執行緒送出。
- **網路隔離**：設定 `ROS_LOCALHOST_ONLY=1` 與獨立的 `ROS_DOMAIN_ID`，DDS 流量不離開容器。

## 7. 姿態表

姿態由所有手臂共用：

| 欄位 | 說明 |
|---|---|
| 關節角 | 任意軸數。僅軸數相同的手臂可「移至關節角」；軸數不符時，介面與積木均顯示錯誤 |
| 工具位置 | 於手臂上「儲存目前姿態」時記錄（場景座標）。任何手臂皆可「移至工具位置」，前提為可到達 |
| 來源手臂 | 儲存姿態時使用的手臂 |

「移動到姿態」積木可選擇「依工具位置」或「依關節角」；跨手臂比較時應使用工具位置。

## 8. 積木任務（`frontend/src/blocks.ts` → `backend/.../programs/`）

| 類別 | 積木 |
|---|---|
| 動作 | 移動到位置（維持目前姿態）、移動到位姿、相對移動、移動到姿態（工具位置 / 關節角）、移動到關節角、回 Home |
| 手臂 | 速度、夾爪開合、等待、輸出訊息 |
| 流程 | 重複 N 次、計數迴圈、條件判斷 |
| 資料 | 變數、算術、比較、邏輯、數學函式、目前 TCP 座標、字串組合 |

處理流程：

1. 前端 `compile()` 將 Blockly workspace 轉為 JSON AST，每個節點帶有積木 id；workspace 一併儲存以供編輯。
2. 後端 `ProgramParser` 重新驗證：節點數上限 5000、巢狀深度上限 30、型別檢查。
3. `ProgramInterpreter` 於伺服器端執行：單位換算（mm、度）、步數上限 200,000（每個敘述與每一輪迴圈各算一步）、數值必須是有限數、動作數上限 20,000、單次等待上限 1 小時；
   軸數不符時回報錯誤並指出對應積木。
4. 執行中的積木 id 經 `/topic/runs` 推播供前端標示；失敗時錯誤標示於對應積木（比較時列出各手臂的原因）。

AST 以 Java 21 的 sealed interface、record 與 pattern matching switch 表示，新增敘述類型時若未處理，編譯即會失敗：

```java
// programs/Program.java（節錄）
public sealed interface Stmt {}
public record MoveSavedPose(String id, long poseId, boolean byTool, MotionType motion) implements Stmt {}

// programs/ProgramInterpreter.java（節錄）
switch (statement) {
    case Program.MoveSavedPose m -> {
        var pose = host.savedPose(m.id(), m.poseId());
        if (m.byTool()) move(m.id(), new MotionCommand.PoseMove(pose.tcp().xyz(), pose.tcp().rpy(), m.motion(), velocity()));
        else { requireJointCount(m.id(), pose.joints().size(), "Pose " + pose.name()); /* ... */ }
    }
    // ...
}
```

## 9. 驗證結果

場景：手臂安裝於 75 cm 高的桌面，前方設有料盒，側邊設有立柱。
任務：移至料盒上方（FREE）→ 直線下降 150 mm → 夾爪閉合 → 直線上升 → 移至另一側 → 回 Home。

| 手臂 | 結果 |
|---|---|
| UR5e | 成功（5 個動作） |
| Franka Panda | 成功（5 個動作） |
| FANUC M-10iA | 成功（5 個動作） |
| Kinova Gen3 | 失敗：回 Home 的 PTP 路徑受阻（系統建議改用 FREE） |

## 10. 限制

| 限制 | 說明 |
|---|---|
| 僅支援 URDF | xacro 需先展開；不支援 SDF、MJCF |
| 無物理模擬 | 不模擬重力、接觸力與實際夾取；僅檢查幾何碰撞與可達性 |
| DAE 貼圖未載入 | 幾何與顏色正常顯示 |
| mimic 關節不模擬 | 夾爪開合以 IO 狀態表示，3D 中手指不移動 |
| 每個模擬器一支手臂 | 需同時模擬更多手臂時，增加 sim-runtime 並加入 `SIM_RUNTIMES` |
| 場景模型複雜度 | 碰撞檢查使用原始 mesh，工作站模型建議先簡化 |
