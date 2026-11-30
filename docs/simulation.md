# 沒有實機，也能模擬任何一家的手臂

**主打功能**：上傳任何一家手臂的 URDF（或一鍵匯入開源手臂），平台自動產生 MoveIt 設定、啟動模擬手臂；
把你的工作環境建成「場景」，再用 Scratch 式的積木組合任務，一次比較多支手臂**做不做得到**。

ROS 2 + MoveIt 都在這個 repo 的 `sim-runtime/` 容器裡，不需要另外安裝 ROS，clone 下來 `docker compose up` 就能用。

```
瀏覽器 ──上傳 zip / 匯入開源手臂──▶ Spring Boot ──解析、驗證 URDF──▶ MinIO（原始檔）
                                     │
                                     │ POST /api/model（URDF + mesh + 參數 + 場景 + 場景 mesh）
                                     ▼
                 sim-runtime 容器 × N（ROS 2 Humble，amd64 / arm64）
                   generator.py → SRDF、kinematics、joint_limits、ros2_controllers…
                   ros2 launch  → robot_state_publisher + ros2_control（mock 硬體）+ move_group
                   bridge.py    → HTTP :8090（規劃、執行、狀態、IO）
```

## 1. 使用流程

1. **手臂** → ＋ 新增手臂：上傳 `.zip`（URDF + mesh，可附 `robot.yaml`），或從清單匯入開源手臂。
2. 點手臂進入模擬頁：檢查 3D 外觀與關節方向，調整模擬參數（第 4 節），按 **啟動模擬**（約 5–20 秒）。
3. **場景** → ＋ 新增場景：手臂安裝位置、地板、桌子／料盒／立柱，或上傳工作站的 CAD（STL / OBJ / DAE）。
4. 回到手臂頁選場景，用滑桿或直線微動移動手臂，按 **儲存目前姿態**。
5. **任務** → ＋ 新增任務 → 選「簡易任務」或「積木任務」。
6. 執行：選場景、勾一支或多支手臂 → 依序載入並執行，最後得到比較表（成功／失敗原因／動作數／秒數），
   失敗的積木會標上各手臂的錯誤訊息。

### 開源手臂（一鍵匯入）

來自模擬器映像裡安裝的 ROS 套件（`sim-runtime/sim_runtime/samples.py`），repo 本身不放任何廠商檔案：

| 手臂 | 軸數 | ROS 套件 | 授權 |
|---|---|---|---|
| Universal Robots UR5e / UR10e | 6 | `ur_description` | BSD-3-Clause |
| Kinova Gen3 | 7 | `kortex_description` | BSD |
| Franka Emika Panda | 7 | `moveit_resources_panda_description` | BSD |
| FANUC M-10iA | 6 | `moveit_resources_fanuc_description` | BSD |
| Pilz PRBT | 6 | `moveit_resources_prbt_support` | Apache 2.0 |
| Demo 6-DOF | 6 | 本專案（`sim-runtime/samples/demo-6dof`） | — |

匯入時 xacro 已經展開、mesh 路徑已整理好，Home 和 TCP 等參數也先填好。

### robot.yaml（選填，放在上傳的 zip 裡）

```yaml
urdf: urdf/my_arm.urdf                 # zip 裡有多個 .urdf 時指定
base_link: base_link
tip_link: tool0
tcp_offset: [0, 0, 0.10, 0, 0, 0]      # 從 tip_link 算起，公尺 / 弧度
home_pose: [0, -0.5, 1.2, 0, 1.0, 0]   # 每個手臂關節一個值（弧度）
max_acceleration: 2.0                  # rad/s²
allowed_collisions:
  - [left_finger, right_finger]
```

## 2. 上傳時後端做什麼（`backend/.../models/`）

| 步驟 | 類別 | 重點 |
|---|---|---|
| 讀 zip | `ModelPackageReader` | 最多 3000 個檔案、總計 500 MB、單檔 200 MB（防 zip bomb）；拒絕 `..` 與絕對路徑（防 zip slip） |
| 解析 URDF | `UrdfParser` | 關閉 DOCTYPE（防 XXE）；找出 root link、關節鏈、手臂關節 |
| 找 mesh | `ModelPackageReader#resolveMesh` | 支援 `package://pkg/...`、相對路徑、`file://`；找不到的會從 URDF 移除並列為提醒 |
| 猜 tip | `UrdfStructure#guessTip` | 沿著鏈往下走，遇到分岔（例如兩根手指）就停在分岔前 |
| 檢查 | `RobotModelService` | 有外觀但沒碰撞幾何、沒有速度限制、mimic 關節……列成提醒，不擋上傳 |
| 存檔 | `ObjectStore`（MinIO） | 原始檔存 MinIO，結構與參數存 MariaDB；DB 寫入失敗會刪掉已上傳的物件（補償） |

## 3. 自動產生 MoveIt 設定（`sim-runtime/sim_runtime/generator.py`）

| 產生的檔案 | 內容 |
|---|---|
| `sim.urdf` | 新的根 `armops_world`：手臂掛在場景的安裝位置下，場景物件也掛在它下面；mesh 改成 `file://`；移除廠商 `<ros2_control>` / gazebo / transmission，換成 `mock_components/GenericSystem`；加上 `armops_tcp` |
| `sim.srdf` | 規劃群組 `arm`（base → tcp）；**只**停用「相鄰」與「剛性連在一起」的 link 對 |
| `kinematics.yaml` | KDL，timeout 0.1 s |
| `joint_limits.yaml` | URDF 的速度限制 + 頁面設定的加速度；Pilz 需要的笛卡兒限制 |
| `ros2_controllers.yaml` | `joint_state_broadcaster` + `arm_controller`（JointTrajectoryController） |
| `meta.json` | 群組、控制器、關節、home、場景物件名稱、警告 |

**為什麼不自動算「永遠不會碰撞」的 link 對？** MoveIt Setup Assistant 用隨機取樣，把「沒撞過」的組合停用；
取樣不夠時會把其實會撞的組合也停用，規劃出的路徑就會讓手臂撞到自己。這裡選擇保守：只停用一定安全的組合，
其他在 Home 就互相接觸的 link 會**列成提醒**，由使用者判斷後加進「允許碰撞」。

## 4. 模擬參數是什麼

| 參數 | 意思 | 什麼時候要改 |
|---|---|---|
| **Base link** | 規劃群組的起點，通常是手臂底座（URDF 的根） | 很少要改 |
| **Tip link** | 規劃群組的終點：最後一軸的法蘭（tool0 / flange） | 自動猜錯時（例如停在夾爪某一節） |
| **TCP 偏移** | 工具中心點相對 tip link 的位置與角度（mm、度） | 裝了夾爪、噴頭時，填工具尖端離法蘭多遠。積木裡的 X/Y/Z、直線移動、存姿態的工具位置都是指這個點 |
| **Home** | 模擬開始時的關節角，也是「回 Home」的目標 | 全部 0° 常常是奇異點（手臂伸直朝上），規劃會失敗；設一個正常的姿勢。可用滑桿擺好再按「把滑桿位置設為 Home」 |
| **最大角加速度** | 每個關節的加速度上限（rad/s²）；URDF 沒有這個值，PTP / LIN 規劃器需要 | 動作看起來太猛或太慢 |
| **允許碰撞的 link 組合** | 碰撞檢查要略過的 link 對 | 兩個 link 一直貼在一起（夾爪兩根手指）時，每個姿態都會被判定碰撞；確定無害才加 |

地板、桌子、障礙物和安裝位置不屬於手臂，而是**場景**（第 5 節），所有手臂共用。

## 5. 場景與座標

- 場景座標（世界座標）：Z 朝上，原點在地板。手臂裝在「安裝位置」（x y z + roll pitch yaw），
  例如裝在 75 cm 高的桌上 → Z = 750 mm；倒吊 → R = 180°。
- 物件：方塊（長寬高）、圓柱（半徑、長度）、球（半徑）、匯入模型（STL / OBJ / DAE，縮放選 mm / cm / m）。
  全部變成 URDF 裡固定在世界上的 link，MoveIt 規劃時會避開，也會檢查手臂會不會撞上。
- **積木裡的位置、姿態表的工具位置、畫面上的 TCP 都是場景座標**。所以同一個程式（例如「移到料盒上方」）
  可以直接拿到不同手臂上比較，不用換算每支手臂的基座座標。
- 換場景 = 重新推送給模擬器（約 5–20 秒）。

## 6. 模擬執行（`sim-runtime/sim_runtime/bridge.py`）

| API | 說明 |
|---|---|
| `GET /api/state` | 關節角、`arm_status`、TCP（場景座標）、IO、目前 motion 的 id 與狀態 |
| `POST /api/plan` | `type`: `joint` / `pose` / `relative`；`motion`: `PTP` / `LIN` / `FREE`；`velocity` 0–1 |
| `POST /api/execute` | 執行剛才的規劃，回傳 `motion_id` |
| `POST /api/arm_control` | `cancel` / `stop`（latch）/ `clear` |
| `POST /api/io` | 模擬夾爪等數位輸出 |
| `GET` / `POST /api/model` | 載入狀態與提醒 / 換手臂與場景 |
| `GET /api/samples`、`/api/samples/{id}.zip` | 開源手臂清單與套件 |

- **PTP / LIN**：Pilz industrial motion planner。位姿目標先呼叫 `/compute_ik`（避開碰撞、以目前姿態為種子）解出關節角再交給 Pilz。
- **FREE**：OMPL RRTConnect，會繞過障礙物。
- 失敗訊息會說明原因：「目標搆不到或會撞」「LIN 路徑被擋住，試試 FREE」「手臂現在就卡在某物件裡」。
- Action client 放在自己的單執行緒 executor：rclpy（Humble）的 ActionClient 不是 thread-safe，
  從 HTTP 執行緒直接送 goal，偶爾會漏掉回應，動作就永遠停在「執行中」。
- **網路隔離**：`ROS_LOCALHOST_ONLY=1` + 獨立 `ROS_DOMAIN_ID`，DDS 流量不出容器，也不會干擾同網段的其他 ROS 系統。

## 7. 姿態表（所有手臂共用）

| 欄位 | 說明 |
|---|---|
| 關節角 | 任意軸數。只有**軸數相同**的手臂能「到關節角」；軸數不同時，畫面與積木都會顯示錯誤 |
| 工具位置 | 在手臂上按「儲存目前姿態」才有（場景座標）。**任何手臂**都能「到工具位置」，只要搆得到 |
| 來源手臂 | 在哪支手臂上存的 |

「移動到姿態」積木可選「依工具位置」或「依關節角」。跨手臂比較時用「工具位置」。

## 8. 積木程式（`frontend/src/blocks.ts` → `backend/.../programs/`）

| 類別 | 積木 |
|---|---|
| 動作 | 移動到位置（保持目前姿態）、移動到位姿、相對移動、移動到姿態（工具位置／關節角）、移動到關節角、回 Home |
| 手臂 | 速度 %、夾爪開／關、等待秒數、輸出訊息 |
| 流程 | 重複 N 次、for 迴圈、如果／否則 |
| 資料 | 變數、四則運算、比較、邏輯、數學函式、目前 TCP 座標、字串串接 |

1. 前端 `compile()` 把 Blockly workspace 轉成 JSON AST，每個節點帶著積木 id；workspace 也一起存。
2. 後端 `ProgramParser` **重新驗證**：節點上限 5000、深度上限 30、型別檢查。
3. `ProgramInterpreter` 在伺服器端執行：mm / 度換算、步數上限 200,000、動作上限 20,000、單次等待上限 1 小時；
   軸數不符時明確報錯，指出是哪一塊積木。
4. 執行中的積木 id 推到 `/topic/runs`，前端高亮；失敗時錯誤掛在那一塊積木上（比較時列出每支手臂的原因）。

Java 用 **sealed interface + record + pattern matching switch**（Java 21）表示 AST：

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
    // ……sealed：漏掉任何一種敘述，編譯器就會報錯
}
```

## 9. 實測結果（工作桌場景：手臂裝在 75 cm 桌上，前方料盒、側邊立柱）

任務：移到料盒上方（FREE）→ 直線下降 150 mm → 夾爪 → 直線上升 → 移到另一側 → 回 Home。

| 手臂 | 結果 |
|---|---|
| UR5e | 成功，5 個動作 |
| Panda | 成功，5 個動作 |
| FANUC M-10iA | 成功，5 個動作 |
| Kinova Gen3 | 失敗：回 Home 的 PTP 路徑被擋住（訊息建議改用 FREE） |

## 10. 限制

| 限制 | 說明 |
|---|---|
| 只接受 URDF | xacro 要先展開；不支援 SDF / MJCF |
| 沒有物理 | 不模擬重力、接觸力、真的夾起物件；只檢查幾何碰撞與可達性 |
| DAE 貼圖不載入 | 幾何和顏色正常 |
| mimic 關節不模擬 | 夾爪開合用 IO 狀態表示，3D 裡手指不會動 |
| 一個模擬器一支手臂 | 同時模擬更多支：多開 sim-runtime 並加進 `SIM_RUNTIMES` |
| 場景 mesh 越細越慢 | 碰撞檢查用原始 mesh；工作站 CAD 建議先簡化 |
